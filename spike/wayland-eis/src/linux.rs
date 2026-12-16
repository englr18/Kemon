//! The actual Wayland spike. Compiled and run only inside the Fedora VM.

use std::{
    collections::HashMap,
    env,
    fmt::Display,
    os::{fd::AsRawFd, unix::net::UnixStream},
    process::{Command, ExitCode},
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

const STARTUP_TIMEOUT: Duration = Duration::from_secs(30);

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

/// One failure with its operator-facing class and the raw cause.
#[derive(Debug)]
struct SpikeError {
    kind: FailureKind,
    detail: String,
}

fn spike_error(kind: FailureKind, detail: impl Display) -> SpikeError {
    SpikeError {
        kind,
        detail: detail.to_string(),
    }
}

fn ashpd_kind(error: &AshpdError) -> FailureKind {
    match error {
        AshpdError::Response(ResponseError::Cancelled) => FailureKind::Denied,
        AshpdError::Portal(PortalError::Cancelled(_)) => FailureKind::Denied,
        AshpdError::RequiresVersion(..) => FailureKind::PortalTooOld,
        _ => consent::classify(&error.to_string()),
    }
}

fn ashpd_error(context: &str, error: &AshpdError) -> SpikeError {
    spike_error(ashpd_kind(error), format!("{context}: {error}"))
}

fn fail(error: SpikeError) -> ExitCode {
    eprintln!("{}", consent::outcome(error.kind).message);
    eprintln!("Detail: {}", error.detail);
    eprintln!("RESULT: FAIL ({:?})", error.kind);
    ExitCode::FAILURE
}

fn compositor_version() -> String {
    let desktop = env::var("XDG_CURRENT_DESKTOP")
        .unwrap_or_default()
        .to_ascii_lowercase();
    let commands: &[&str] = if desktop.contains("gnome") {
        &["gnome-shell"]
    } else if desktop.contains("kde") {
        &["plasmashell", "kwin_wayland"]
    } else {
        &[]
    };
    let mut versions = Vec::new();
    for command in commands {
        if let Ok(output) = Command::new(command).arg("--version").output() {
            if output.status.success() {
                let stdout = String::from_utf8_lossy(&output.stdout);
                if let Some(line) = stdout.lines().next() {
                    versions.push(format!("{command} {line}"));
                }
            }
        }
    }
    if versions.is_empty() {
        "<unknown>".to_string()
    } else {
        versions.join("; ")
    }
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
    println!("Compositor version: {}", compositor_version());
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
    /// Last serial reported by EIS; passed to every emulated frame.
    last_serial: u32,
    /// Increasing transaction id for `start_emulating`.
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

    fn handle_event(&mut self, event: ei::Event) -> Result<(), SpikeError> {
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
                let data = self.seats.entry(seat.clone()).or_default();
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
                let data = self.devices.entry(device.clone()).or_default();
                match request {
                    ei::device::Event::Name { name } => {
                        data.name = Some(name.clone());
                        println!("EIS device name: {name}");
                    }
                    ei::device::Event::DeviceType { device_type } => {
                        println!("EIS device type: {device_type:?}");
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
                                self.inject(device)?;
                            } else {
                                self.ready.push(device);
                            }
                        }
                    }
                    ei::device::Event::Resumed { serial } => {
                        self.last_serial = serial;
                        if self.ready.contains(&device) {
                            self.inject(device)?;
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

    fn inject(&mut self, device: ei::Device) -> Result<(), SpikeError> {
        if self.injected {
            return Ok(());
        }
        let pointer: ei::Pointer = self
            .devices
            .get(&device)
            .and_then(DeviceData::interface)
            .ok_or_else(|| spike_error(FailureKind::Other, "pointer interface disappeared"))?;
        let button: ei::Button = self
            .devices
            .get(&device)
            .and_then(DeviceData::interface)
            .ok_or_else(|| spike_error(FailureKind::Other, "button interface disappeared"))?;

        let base_timestamp = monotonic_micros()?;
        let serial = self.last_serial;
        let mut sequence = self.sequence;
        let mut frame = 0u64;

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
                Step::Frame => {
                    device.frame(serial, base_timestamp + frame * 1_000);
                    frame += 1;
                }
                Step::StopEmulating => device.stop_emulating(serial),
            }
        }
        self.sequence = sequence;
        self.injected = true;
        println!(
            "INJECTED: {} relative-motion frames + left press/release over ConnectToEIS/EIS",
            self.motion_frames * 2
        );
        Ok(())
    }
}

fn monotonic_micros() -> Result<u64, SpikeError> {
    let ts = rustix::time::clock_gettime(rustix::time::ClockId::Monotonic);
    ts.tv_sec
        .try_into()
        .ok()
        .and_then(|secs: u64| secs.checked_mul(1_000_000))
        .and_then(|micros| micros.checked_add((ts.tv_nsec / 1_000) as u64))
        .ok_or_else(|| spike_error(FailureKind::Other, "monotonic timestamp overflow"))
}

/// Consume EIS events until `deadline`, so a revocation during the hold window
/// is still observed instead of being hidden by a blind sleep.
async fn pump_events<S>(
    events: &mut EiEventStream,
    state: &mut State,
    closed: &mut S,
    context: &ei::Context,
    deadline: tokio::time::Instant,
    stop_when_injected: bool,
) -> Result<(), SpikeError>
where
    S: futures_util::Stream<Item = HashMap<String, zbus::zvariant::OwnedValue>> + Unpin,
{
    loop {
        let remaining = deadline.saturating_duration_since(tokio::time::Instant::now());
        if remaining.is_zero() {
            return Ok(());
        }
        tokio::select! {
            _ = tokio::time::sleep(remaining) => return Ok(()),
            _ = closed.next() => {
                return Err(spike_error(
                    FailureKind::Revoked,
                    "portal Session.Closed received (consent revoked or session ended)",
                ));
            }
            message = events.next() => match message {
                Some(Ok(PendingRequestResult::Request(event))) => {
                    state.handle_event(event)?;
                }
                Some(Ok(PendingRequestResult::ParseError(message))) => {
                    return Err(spike_error(FailureKind::Other, format!("EI parse error: {message}")));
                }
                Some(Ok(PendingRequestResult::InvalidObject(id))) => {
                    eprintln!("Ignoring event for invalid EI object {id}");
                }
                Some(Err(error)) => {
                    return Err(spike_error(consent::classify(&error.to_string()), format!("EIS I/O: {error}")));
                }
                None => {
                    return Err(spike_error(
                        FailureKind::Revoked,
                        "EIS connection closed (session ended, compositor restarted, or consent revoked)",
                    ));
                }
            },
        }
        context
            .flush()
            .map_err(|error| spike_error(FailureKind::Other, format!("EIS flush: {error}")))?;
        if stop_when_injected && state.injected {
            return Ok(());
        }
    }
}

async fn run(args: Args) -> Result<(), SpikeError> {
    let portal = RemoteDesktop::new()
        .await
        .map_err(|error| ashpd_error("RemoteDesktop::new", &error))?;
    report_environment(portal.version());

    // Both ConnectToEIS and persist_mode/restore_token were added in v2.
    if portal.version() < 2 {
        return Err(spike_error(
            FailureKind::PortalTooOld,
            format!(
                "RemoteDesktop v{} lacks ConnectToEIS and persistence (both need v2)",
                portal.version()
            ),
        ));
    }
    let available = portal
        .available_device_types()
        .await
        .map_err(|error| ashpd_error("AvailableDeviceTypes", &error))?;
    println!("AvailableDeviceTypes={available:?}");

    let session = portal
        .create_session(CreateSessionOptions::default())
        .await
        .map_err(|error| ashpd_error("CreateSession", &error))?;

    let mut select =
        SelectDevicesOptions::default().set_devices(BitFlags::from(DeviceType::Pointer));
    if args.persist {
        select = select.set_persist_mode(PersistMode::ExplicitlyRevoked);
    }
    if let Some(token) = args.restore_token.as_deref() {
        select = select.set_restore_token(token);
        println!("Reusing the restore token supplied on the command line");
    }
    let select_request = portal
        .select_devices(&session, select)
        .await
        .map_err(|error| ashpd_error("SelectDevices", &error))?;
    select_request
        .response()
        .map_err(|error| ashpd_error("SelectDevices response", &error))?;

    let start_request = portal
        .start(&session, None, StartOptions::default())
        .await
        .map_err(|error| ashpd_error("Start", &error))?;
    let selected = start_request
        .response()
        .map_err(|error| ashpd_error("Start response (consent dialog)", &error))?;
    println!("Selected devices: {:?}", selected.devices());
    match selected.restore_token() {
        Some(token) => println!("RESTORE_TOKEN={token}"),
        None => println!("RESTORE_TOKEN=<none> (pass --persist to request one)"),
    }

    let mut closed = session
        .receive_closed()
        .await
        .map_err(|error| ashpd_error("Session.ReceiveClosed", &error))?;

    let fd = portal
        .connect_to_eis(&session, ConnectToEISOptions::default())
        .await
        .map_err(|error| ashpd_error("ConnectToEIS", &error))?;
    println!("ConnectToEIS returned fd {}", fd.as_raw_fd());
    let stream = UnixStream::from(fd);
    let context = ei::Context::new(stream)
        .map_err(|error| spike_error(FailureKind::Other, format!("ei::Context::new: {error}")))?;

    let mut events = EiEventStream::new(context.clone())
        .map_err(|error| spike_error(FailureKind::Other, format!("EiEventStream::new: {error}")))?;
    let handshake = ei_handshake(
        &mut events,
        "kemon-wayland-spike",
        ei::handshake::ContextType::Sender,
    )
    .await
    .map_err(|error| spike_error(FailureKind::Other, format!("EI handshake: {error}")))?;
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
    context
        .flush()
        .map_err(|error| spike_error(FailureKind::Other, format!("EIS flush: {error}")))?;

    let deadline = tokio::time::Instant::now() + STARTUP_TIMEOUT;
    pump_events(
        &mut events,
        &mut state,
        &mut closed,
        &context,
        deadline,
        true,
    )
    .await?;
    if !state.injected {
        return Err(spike_error(
            FailureKind::Other,
            "timed out waiting for a resumed EIS pointer device",
        ));
    }

    if args.hold_secs > 0 {
        println!(
            "Holding open for {}s so the result is observable...",
            args.hold_secs
        );
        let hold_deadline = tokio::time::Instant::now() + Duration::from_secs(args.hold_secs);
        pump_events(
            &mut events,
            &mut state,
            &mut closed,
            &context,
            hold_deadline,
            false,
        )
        .await?;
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
        Err(error) => fail(error),
    }
}
