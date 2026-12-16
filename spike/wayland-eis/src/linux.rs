//! The actual Wayland spike. Compiled and run only inside the Fedora VM.

use std::{
    collections::HashMap,
    env,
    fmt::Display,
    os::{fd::AsRawFd, unix::net::UnixStream},
    process::ExitCode,
    time::Duration,
};

use ashpd::{
    desktop::{
        remote_desktop::{
            ConnectToEISOptions, DeviceType, RemoteDesktop, SelectDevicesOptions, StartOptions,
        },
        CreateSessionOptions, PersistMode, ResponseError,
    },
    Error as AshpdError, PortalError,
};
use enumflags2::BitFlags;
use futures_util::StreamExt;
use reis::{
    ei::{self, button::ButtonState},
    tokio::{ei_handshake, EiEventStream},
    Interface, PendingRequestResult,
};

use crate::{
    consent::{self, FailureKind},
    inject::{self, Step},
};

#[derive(Debug)]
struct Args {
    persist: bool,
    restore_token: Option<String>,
    motion_frames: usize,
    hold_secs: u64,
}

impl Default for Args {
    fn default() -> Self {
        Self {
            persist: false,
            restore_token: None,
            motion_frames: 12,
            hold_secs: 2,
        }
    }
}

fn usage() -> ! {
    println!(
        "Usage: kemon-wayland-spike [--persist] [--restore-token TOKEN] \
         [--motion-frames N] [--hold SECS]\n\n\
         Run inside a GNOME or KDE Wayland session. Approve the RemoteDesktop \
         consent dialog; the spike then moves the cursor diagonally and clicks \
         the left button over the portal/EIS path. No C libei, no uinput."
    );
    std::process::exit(0);
}

fn parse_args() -> Result<Args, String> {
    let mut args = Args::default();
    let mut iter = env::args().skip(1);
    while let Some(arg) = iter.next() {
        match arg.as_str() {
            "--help" | "-h" => usage(),
            "--persist" => args.persist = true,
            "--restore-token" => {
                args.restore_token = Some(
                    iter.next()
                        .ok_or("--restore-token requires a value".to_string())?,
                );
            }
            "--motion-frames" => {
                let value = iter
                    .next()
                    .ok_or("--motion-frames requires a value".to_string())?;
                args.motion_frames = value
                    .parse()
                    .map_err(|_| format!("invalid --motion-frames: {value}"))?;
            }
            "--hold" => {
                let value = iter.next().ok_or("--hold requires a value".to_string())?;
                args.hold_secs = value
                    .parse()
                    .map_err(|_| format!("invalid --hold: {value}"))?;
            }
            other => return Err(format!("unknown argument: {other}")),
        }
    }
    Ok(args)
}

fn ashpd_kind(error: &AshpdError) -> FailureKind {
    match error {
        AshpdError::Response(ResponseError::Cancelled) => FailureKind::Denied,
        AshpdError::Portal(PortalError::Cancelled(_)) => FailureKind::Denied,
        AshpdError::RequiresVersion(..) => FailureKind::PortalTooOld,
        _ => consent::classify(&error.to_string()),
    }
}

fn fail(kind: FailureKind, detail: impl Display) -> ExitCode {
    eprintln!("{}", consent::outcome(kind).message);
    eprintln!("Detail: {detail}");
    eprintln!("RESULT: FAIL ({kind:?})");
    ExitCode::FAILURE
}

fn report_environment(portal_version: u32) {
    for key in [
        "XDG_CURRENT_DESKTOP",
        "XDG_SESSION_TYPE",
        "DESKTOP_SESSION",
        "WAYLAND_DISPLAY",
        "XDG_RUNTIME_DIR",
    ] {
        println!(
            "{key}={}",
            env::var(key).unwrap_or_else(|_| "<unset>".into())
        );
    }
    println!("RemoteDesktop portal interface version={portal_version}");
}

#[derive(Default)]
struct SeatData {
    name: Option<String>,
    capabilities: HashMap<String, u64>,
}

#[derive(Default)]
struct DeviceData {
    name: Option<String>,
    device_type: Option<ei::device::DeviceType>,
    interfaces: HashMap<String, reis::Object>,
}

impl DeviceData {
    fn interface<T: Interface>(&self) -> Option<T> {
        self.interfaces.get(T::NAME)?.clone().downcast()
    }

    fn has_pointer_and_button(&self) -> bool {
        self.interface::<ei::Pointer>().is_some() && self.interface::<ei::Button>().is_some()
    }
}

struct State {
    connection: ei::Connection,
    seats: HashMap<ei::Seat, SeatData>,
    devices: HashMap<ei::Device, DeviceData>,
    /// Devices that finished setup and advertise pointer + button.
    ready: Vec<ei::Device>,
    last_serial: u32,
    sequence: u32,
    injected: bool,
    motion_frames: usize,
}

impl State {
    fn new(connection: ei::Connection, last_serial: u32, motion_frames: usize) -> Self {
        Self {
            connection,
            seats: HashMap::new(),
            devices: HashMap::new(),
            ready: Vec::new(),
            last_serial,
            sequence: 0,
            injected: false,
            motion_frames,
        }
    }

    fn handle_event(&mut self, event: ei::Event, context: &ei::Context) -> Result<(), String> {
        match event {
            ei::Event::Connection(_connection, request) => match request {
                ei::connection::Event::Seat { seat } => {
                    println!("EIS seat announced");
                    self.seats.insert(seat, SeatData::default());
                }
                ei::connection::Event::Ping { ping } => {
                    ping.done(0);
                }
                _ => {}
            },
            ei::Event::Seat(seat, request) => {
                let Some(data) = self.seats.get_mut(&seat) else {
                    return Ok(());
                };
                match request {
                    ei::seat::Event::Name { name } => {
                        data.name = Some(name.clone());
                        println!("EIS seat name: {name}");
                    }
                    ei::seat::Event::Capability { mask, interface } => {
                        println!("EIS capability: {interface} mask={mask:#x}");
                        data.capabilities.insert(interface, mask);
                    }
                    ei::seat::Event::Done => {
                        let mask = data.capabilities.values().fold(0u64, |a, b| a | b);
                        println!("Binding seat capabilities {mask:#x}");
                        seat.bind(mask);
                        self.connection.sync(1);
                    }
                    ei::seat::Event::Device { device } => {
                        println!("EIS device announced");
                        self.devices.insert(device, DeviceData::default());
                    }
                    _ => {}
                }
            }
            ei::Event::Device(device, request) => {
                let Some(data) = self.devices.get_mut(&device) else {
                    return Ok(());
                };
                match request {
                    ei::device::Event::Name { name } => {
                        data.name = Some(name.clone());
                        println!("EIS device name: {name}");
                    }
                    ei::device::Event::DeviceType { device_type } => {
                        data.device_type = Some(device_type);
                    }
                    ei::device::Event::Interface { object } => {
                        println!("EIS device interface: {}", object.interface());
                        data.interfaces
                            .insert(object.interface().to_owned(), object);
                    }
                    ei::device::Event::Done => {
                        if device.version() >= 3 {
                            device.ready();
                        }
                        if data.has_pointer_and_button() {
                            println!(
                                "EIS device ready (ei_device v{}), pointer + button available",
                                device.version()
                            );
                            if device.version() < 3 {
                                // Older ei_device has no `resumed` handshake step.
                                self.inject(device, context)?;
                            } else {
                                self.ready.push(device);
                            }
                        }
                    }
                    ei::device::Event::Resumed { serial } => {
                        self.last_serial = serial;
                        if self.ready.contains(&device) {
                            self.inject(device, context)?;
                        }
                    }
                    ei::device::Event::Paused { serial } => {
                        self.last_serial = serial;
                        println!("EIS device paused (serial {serial})");
                    }
                    _ => {}
                }
            }
            _ => {}
        }
        Ok(())
    }

    fn inject(&mut self, device: ei::Device, context: &ei::Context) -> Result<(), String> {
        if self.injected {
            return Ok(());
        }
        let pointer: ei::Pointer = self
            .devices
            .get(&device)
            .and_then(DeviceData::interface)
            .ok_or("pointer interface disappeared before injection")?;
        let button: ei::Button = self
            .devices
            .get(&device)
            .and_then(DeviceData::interface)
            .ok_or("button interface disappeared before injection")?;

        let timestamp = monotonic_micros()?;
        let serial = self.last_serial;
        let mut sequence = self.sequence;

        for step in inject::plan(self.motion_frames, 12.0) {
            match step {
                Step::StartEmulating => {
                    device.start_emulating(serial, sequence);
                    sequence += 1;
                }
                Step::Motion { dx, dy } => pointer.motion_relative(dx, dy),
                Step::Button { code, press } => button.button(
                    code,
                    if press {
                        ButtonState::Press
                    } else {
                        ButtonState::Released
                    },
                ),
                Step::Frame => device.frame(serial, timestamp),
                Step::StopEmulating => device.stop_emulating(serial),
            }
        }
        self.sequence = sequence;
        context
            .flush()
            .map_err(|e| format!("EIS flush failed: {e}"))?;
        self.injected = true;
        println!(
            "INJECTED: {} relative-motion frames + left press/release over ConnectToEIS/EIS",
            self.motion_frames * 2
        );
        Ok(())
    }
}

fn monotonic_micros() -> Result<u64, String> {
    let ts = rustix::time::clock_gettime(rustix::time::ClockId::Monotonic);
    ts.tv_sec
        .try_into()
        .ok()
        .and_then(|secs: u64| secs.checked_mul(1_000_000))
        .and_then(|micros| micros.checked_add((ts.tv_nsec / 1_000) as u64))
        .ok_or_else(|| "monotonic timestamp overflow".to_string())
}

async fn run(args: Args) -> Result<(), (FailureKind, String)> {
    let portal = RemoteDesktop::new()
        .await
        .map_err(|e| (ashpd_kind(&e), format!("RemoteDesktop::new: {e}")))?;
    report_environment(portal.version());
    let available = portal
        .available_device_types()
        .await
        .map_err(|e| (ashpd_kind(&e), format!("AvailableDeviceTypes: {e}")))?;
    println!("AvailableDeviceTypes={available:?}");
    if portal.version() < 2 {
        return Err((
            FailureKind::PortalTooOld,
            format!(
                "RemoteDesktop v{} lacks ConnectToEIS (needs v2)",
                portal.version()
            ),
        ));
    }
    if args.persist && portal.version() < 3 {
        println!(
            "NOTE: RemoteDesktop v{} predates persist_mode/restore_token (v3); \
             persistence options may be ignored by this backend.",
            portal.version()
        );
    }

    let session = portal
        .create_session(CreateSessionOptions::default())
        .await
        .map_err(|e| (ashpd_kind(&e), format!("CreateSession: {e}")))?;

    let mut select =
        SelectDevicesOptions::default().set_devices(BitFlags::from(DeviceType::Pointer));
    if args.persist {
        select = select.set_persist_mode(PersistMode::ExplicitlyRevoked);
    }
    if let Some(token) = args.restore_token.as_deref() {
        select = select.set_restore_token(token);
        println!("Reusing restore token: {token}");
    }
    let select_request = portal
        .select_devices(&session, select)
        .await
        .map_err(|e| (ashpd_kind(&e), format!("SelectDevices: {e}")))?;
    select_request
        .response()
        .map_err(|e| (ashpd_kind(&e), format!("SelectDevices response: {e}")))?;

    let start_request = portal
        .start(&session, None, StartOptions::default())
        .await
        .map_err(|e| (ashpd_kind(&e), format!("Start: {e}")))?;
    let selected = start_request.response().map_err(|e| {
        (
            ashpd_kind(&e),
            format!("Start response (consent dialog): {e}"),
        )
    })?;
    println!("Selected devices: {:?}", selected.devices());
    match selected.restore_token() {
        Some(token) => println!("RESTORE_TOKEN={token}"),
        None => println!("RESTORE_TOKEN=<none> (pass --persist to request one)"),
    }

    let fd = portal
        .connect_to_eis(&session, ConnectToEISOptions::default())
        .await
        .map_err(|e| (ashpd_kind(&e), format!("ConnectToEIS: {e}")))?;
    println!("ConnectToEIS returned fd {}", fd.as_raw_fd());
    let stream = UnixStream::from(fd);
    let context = ei::Context::new(stream)
        .map_err(|e| (FailureKind::Other, format!("ei::Context::new: {e}")))?;

    let mut events = EiEventStream::new(context.clone())
        .map_err(|e| (FailureKind::Other, format!("EiEventStream::new: {e}")))?;
    let handshake = ei_handshake(
        &mut events,
        "kemon-wayland-spike",
        ei::handshake::ContextType::Sender,
    )
    .await
    .map_err(|e| (FailureKind::Other, format!("EI handshake: {e}")))?;
    let mut interfaces: Vec<_> = handshake.negotiated_interfaces.iter().collect();
    interfaces.sort_by_key(|(name, _)| *name);
    for (name, version) in interfaces {
        println!("EI negotiated interface {name} v{version}");
    }

    let mut state = State::new(
        handshake.connection.clone(),
        handshake.serial,
        args.motion_frames,
    );
    let _ = context.flush();

    while !state.injected {
        match events.next().await {
            Some(Ok(PendingRequestResult::Request(event))) => {
                state
                    .handle_event(event, &context)
                    .map_err(|detail| (FailureKind::Other, detail))?;
            }
            Some(Ok(PendingRequestResult::ParseError(message))) => {
                return Err((FailureKind::Other, format!("EI parse error: {message}")));
            }
            Some(Ok(PendingRequestResult::InvalidObject(id))) => {
                eprintln!("Ignoring event for invalid EI object {id}");
            }
            Some(Err(e)) => {
                return Err((consent::classify(&e.to_string()), format!("EIS I/O: {e}")));
            }
            None => {
                return Err((
                    FailureKind::Revoked,
                    "EIS connection closed before injection (session ended or consent revoked)"
                        .to_string(),
                ));
            }
        }
        let _ = context.flush();
    }

    if args.hold_secs > 0 {
        println!(
            "Holding open for {}s so the result is observable...",
            args.hold_secs
        );
        std::thread::sleep(Duration::from_secs(args.hold_secs));
    }
    Ok(())
}

#[tokio::main(flavor = "current_thread")]
pub async fn main() -> ExitCode {
    let args = match parse_args() {
        Ok(args) => args,
        Err(message) => {
            eprintln!("ERROR: {message}");
            eprintln!("RESULT: FAIL (bad arguments)");
            return ExitCode::FAILURE;
        }
    };
    match run(args).await {
        Ok(()) => {
            println!(
                "RESULT: OK — cursor motion and click injected via portal ConnectToEIS + reis"
            );
            ExitCode::SUCCESS
        }
        Err((kind, detail)) => fail(kind, detail),
    }
}
