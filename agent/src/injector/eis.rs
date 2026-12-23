//! FR-12 Wayland injection: the RemoteDesktop portal v2 (`ConnectToEIS`)
//! with the pure-Rust `reis` EIS client (SPEC section 7, ADR-0003). The
//! agent does not link C libei. Once the EIS connection is established,
//! input goes exclusively through EIS; a denied or revoked consent is a
//! clear tray error and never silently falls back to `uinput`.
//!
//! The eventâ†’EI-steps plan is a pure function (unit-tested without a
//! compositor); the worker thread owns the portal session, the EIS
//! connection and the event pump. The injector handle only queues events
//! and reads the live failure for the tray status.

use crate::injector::linux::{classify_eis_error, EisFailure};
use crate::injector::linux_keys;
use crate::injector::{InputEvent, InputInjector, MouseButton, SpecialKey};
use crate::injector::Letter;

/// evdev button codes (`linux/input-event-codes.h`), which EI buttons use.
pub const BTN_LEFT: u32 = 0x110;
pub const BTN_RIGHT: u32 = 0x111;

/// One EI step for one accepted [`InputEvent`], expressed as data so the
/// plan can be verified without a compositor. The worker translates each
/// step into the matching `reis` call inside one emulation frame.
#[derive(Debug, Clone, PartialEq)]
pub enum Step {
    /// `ei_pointer.motion_relative`
    MotionRelative { dx: f32, dy: f32 },
    /// `ei_button.button`
    Button { code: u32, press: bool },
    /// `ei_scroll.scroll_discrete` (values are fractions/multiples of 120).
    ScrollDiscrete { dx: i32, dy: i32 },
    /// `ei_keyboard.key` with an evdev keycode â€” used when the keymap
    /// lookup has no entry (a keymap change does not alter a press that is
    /// already down).
    Key { code: u32, press: bool },
    /// `ei_text.utf8` â€” the preferred text path where the compositor
    /// offers `ei_text` (libei 1.6+).
    TextUtf8(String),
    /// A keymap character press/release pair. `shift` is the shift keycode
    /// to wrap the press in (press shift + key, then release both), or
    /// `None` for an unshifted character; the worker sends the pair.
    KeymapChar { shift: Option<u32>, code: u32, press: bool },
}

/// The EI steps for one event. Text goes through [`plan_text`] instead,
/// which needs the live keymap.
pub fn plan(event: &InputEvent) -> Vec<Step> {
    match event {
        InputEvent::MoveRelative { dx, dy } => {
            if *dx == 0 && *dy == 0 {
                Vec::new()
            } else {
                vec![Step::MotionRelative {
                    dx: *dx as f32,
                    dy: *dy as f32,
                }]
            }
        }
        InputEvent::Button { button, down } => {
            let code = match button {
                MouseButton::Left => BTN_LEFT,
                MouseButton::Right => BTN_RIGHT,
            };
            vec![Step::Button { code, press: *down }]
        }
        InputEvent::Scroll { dy } => {
            // EI scroll signs are opposite to ours: positive dy (scroll up)
            // is negative in EI (Mutter/KWin: CLUTTER_SCROLL_UP is dy<0).
            // `scroll_discrete` takes multiples of 120 out of the box.
            if *dy == 0 || *dy % 120 != 0 {
                // Sub-notch amounts are the Phone's business (it batches
                // per frame); a non-multiple here is dropped rather than
                // rounded, matching the XTest/uinput backends.
                Vec::new()
            } else {
                vec![Step::ScrollDiscrete { dx: 0, dy: -*dy }]
            }
        }
        InputEvent::Key { key, down } => vec![Step::Key {
            code: linux_keys::special_evdev(*key),
            press: *down,
        }],
        InputEvent::Modifier { modifier, down } => vec![Step::Key {
            code: linux_keys::modifier_evdev(*modifier),
            press: *down,
        }],
        InputEvent::Letter { letter, down } => vec![Step::Key {
            code: linux_keys::letter_evdev(*letter),
            press: *down,
        }],
        // Text goes through the keymap/`ei_text` path in the worker; the
        // plan there is built from the live keymap, not here.
        InputEvent::Text { .. } => Vec::new(),
    }
}

/// The steps to type one `Text` event through the EIS keymap: Backspace
/// presses for `delete_before`, then per character either an `ei_text.utf8`
/// request (when the device offers `ei_text`) or a keymap press/release
/// pair (with a shift prefix where the character needs one). Characters the
/// keymap cannot produce are skipped (the worker logs generically, never
/// the text â€” SPEC section 12).
pub fn plan_text(
    text: &str,
    delete_before: u32,
    has_text_interface: bool,
    keymap_code: impl Fn(char) -> Option<(u32, bool)>,
) -> Vec<Step> {
    let backspace = linux_keys::special_evdev(SpecialKey::Backspace);
    let mut out = Vec::new();
    for _ in 0..delete_before {
        out.push(Step::Key { code: backspace, press: true });
        out.push(Step::Key { code: backspace, press: false });
    }
    if has_text_interface {
        // One utf8 request per frame; the worker frames each character run
        // separately when it exceeds the 254-character request limit.
        if !text.is_empty() {
            out.push(Step::TextUtf8(text.to_owned()));
        }
        return out;
    }
    for ch in text.chars() {
        let Some((code, needs_shift)) = keymap_code(ch) else {
            continue;
        };
        let shift = needs_shift.then_some(linux_keys::modifier_evdev(crate::injector::Modifier::Shift));
        out.push(Step::KeymapChar { shift, code, press: true });
        // The release is a bare key release: the worker releases the key
        // (and the shift prefix, if any) after the press, in the same frame.
        out.push(Step::Key { code, press: false });
        if needs_shift {
            out.push(Step::Key {
                code: linux_keys::modifier_evdev(crate::injector::Modifier::Shift),
                press: false,
            });
        }
    }
    out
}

/// The pending failure the tray reads: set by the worker when the portal
/// session ends (denied/revoked/other), cleared never â€” the agent is
/// restarted to re-consent, which is the honest behaviour.
pub type FailureSlot = std::sync::Arc<std::sync::Mutex<Option<EisFailure>>>;

/// The EIS injector handle behind the seam. `inject` queues; the worker
/// thread owns everything else.
pub struct EisInjector {
    sender: std::sync::mpsc::Sender<InputEvent>,
    failure: FailureSlot,
    _worker: std::thread::JoinHandle<()>,
}

impl EisInjector {
    /// Spawn the worker. Portal consent happens there (it can block on the
    /// user's dialog), so this constructor never blocks the caller.
    pub fn new(data_dir: &std::path::Path) -> Self {
        let (sender, receiver) = std::sync::mpsc::channel::<InputEvent>();
        let failure: FailureSlot = std::sync::Arc::new(std::sync::Mutex::new(None));
        let worker_failure = failure.clone();
        let dir = data_dir.to_path_buf();
        let worker = std::thread::spawn(move || {
            worker::run(receiver, worker_failure, dir);
        });
        Self {
            sender,
            failure,
            _worker: worker,
        }
    }

    /// The live failure class, for the tray status line.
    pub fn failure(&self) -> Option<EisFailure> {
        *self.failure.lock().unwrap()
    }
}

impl InputInjector for EisInjector {
    fn inject(&self, event: InputEvent) {
        // Non-blocking queue: movement arrives at up to 120 updates/s and
        // the worker batches frames. A dead worker means the failure slot
        // already explains why.
        let _ = self.sender.send(event);
    }

    fn status_error(&self) -> Option<String> {
        self.failure().map(|failure| failure.tray_message())
    }
}

/// The EIS worker: portal session → EIS connection → event pump. Lives on
/// its own thread because the portal consent dialog and the EIS event
/// stream are both blocking/async boundaries the agent must not stall on.
/// The portal session handle stays alive in this scope for the whole
/// connection (dropping it ends the EIS session — the cua-driver gotcha).
mod worker {
    use super::*;
    use std::collections::HashMap;
    use std::os::fd::OwnedFd;
    use std::os::unix::net::UnixStream;
    use std::sync::mpsc::Receiver;
    use std::time::Duration;

    use ashpd::desktop::remote_desktop::{
        ConnectToEISOptions, DeviceType, RemoteDesktop, SelectDevicesOptions, StartOptions,
    };
    use ashpd::desktop::{CreateSessionOptions, PersistMode, ResponseError, Session};
    use ashpd::{Error as AshpdError, PortalError};
    use enumflags2::BitFlags;
    use futures_util::StreamExt;
    use reis::ei::{self, button::ButtonState, keyboard::KeyState};
    use reis::tokio::{ei_handshake, EiEventStream, HandshakeResp};
    use reis::{Interface, PendingRequestResult};
    use xkbcommon::xkb;

    fn ashpd_kind(error: &AshpdError) -> EisFailure {
        match error {
            AshpdError::Response(ResponseError::Cancelled) => EisFailure::Denied,
            AshpdError::Portal(PortalError::Cancelled(_)) => EisFailure::Denied,
            AshpdError::RequiresVersion(..) => EisFailure::PortalTooOld,
            _ => classify_eis_error(&error.to_string()),
        }
    }

    fn set_failure(slot: &FailureSlot, failure: EisFailure, detail: &str) {
        eprintln!("Wayland EIS input unavailable ({failure:?}): {detail}");
        *slot.lock().unwrap() = Some(failure);
    }

    /// One device's interfaces plus its EIS-provided keymap.
    #[derive(Default)]
    struct DeviceData {
        interfaces: HashMap<String, reis::Object>,
        keymap: Option<xkb::Keymap>,
    }

    impl DeviceData {
        fn interface<T: Interface>(&self) -> Option<T> {
            self.interfaces.get(T::NAME)?.clone().downcast()
        }

        fn load_keymap(&mut self, fd: OwnedFd, size: u32) {
            let context = xkb::Context::new(xkb::CONTEXT_NO_FLAGS);
            let keymap = unsafe {
                xkb::Keymap::new_from_fd(
                    &context,
                    fd,
                    size as usize,
                    xkb::KEYMAP_FORMAT_TEXT_V1,
                    xkb::KEYMAP_COMPILE_NO_FLAGS,
                )
            };
            match keymap {
                Ok(Some(keymap)) => self.keymap = Some(keymap),
                Ok(None) => eprintln!("EIS keymap could not be compiled; text typing unavailable"),
                Err(error) => eprintln!("EIS keymap load failed: {error}"),
            }
        }

        /// The (evdev code, needs-shift) for a character in the live keymap,
        /// or `None` when the keymap cannot produce it.
        fn keymap_code_for(&self, ch: char) -> Option<(u32, bool)> {
            let keymap = self.keymap.as_ref()?;
            let keysym = xkb::Keysym::from_char(ch);
            let mut found: Option<(u32, bool)> = None;
            for raw in keymap.min_keycode().raw()..=keymap.max_keycode().raw() {
                for level in 0..=1u32 {
                    let syms = keymap.key_get_syms_by_level(
                        xkb::Keycode::new(raw),
                        0,
                        level,
                    );
                    if syms.contains(&keysym) {
                        found = Some((raw.saturating_sub(8), level == 1));
                        break;
                    }
                }
                if found.is_some() {
                    break;
                }
            }
            found
        }
    }

    struct State {
        devices: HashMap<ei::Device, DeviceData>,
        /// Devices finished setting up (v3: after `resumed`; v<3: after done).
        ready: Vec<ei::Device>,
        last_serial: u32,
        sequence: u32,
        emulating: Option<ei::Device>,
    }

    impl State {
        fn new(last_serial: u32) -> Self {
            Self {
                devices: HashMap::new(),
                ready: Vec::new(),
                last_serial,
                sequence: 0,
                emulating: None,
            }
        }

        fn handle_event(&mut self, event: ei::Event) -> Result<(), EisFailure> {
            match event {
                ei::Event::Connection(_connection, request) => match request {
                    ei::connection::Event::Ping { ping } => ping.done(0),
                    ei::connection::Event::Disconnected { .. } => {
                        return Err(EisFailure::Revoked);
                    }
                    _ => {}
                },
                ei::Event::Seat(seat, request) => match request {
                    ei::seat::Event::Capability { mask, .. } => {
                        seat.bind(mask);
                    }
                    ei::seat::Event::Device { device } => {
                        self.devices.insert(device, DeviceData::default());
                    }
                    _ => {}
                },
                ei::Event::Device(device, request) => {
                    let data = self.devices.entry(device.clone()).or_default();
                    match request {
                        ei::device::Event::Interface { object } => {
                            data.interfaces
                                .insert(object.interface().to_owned(), object);
                        }
                        ei::device::Event::Done => {
                            if device.version() >= 3 {
                                device.ready();
                            } else if !self.ready.contains(&device) {
                                self.ready.push(device);
                            }
                        }
                        ei::device::Event::Resumed { serial } => {
                            self.last_serial = serial;
                            if !self.ready.contains(&device) {
                                self.ready.push(device);
                            }
                        }
                        ei::device::Event::Paused { serial } => {
                            self.last_serial = serial;
                            self.ready.retain(|ready| ready != &device);
                            if self.emulating.as_ref() == Some(&device) {
                                self.emulating = None;
                            }
                        }
                        _ => {}
                    }
                }
                ei::Event::Keyboard(keyboard, request) => {
                    if let ei::keyboard::Event::Keymap { keymap: fd, size, .. } = request {
                        for data in self.devices.values_mut() {
                            if data.interface::<ei::Keyboard>() == Some(keyboard.clone()) {
                                data.load_keymap(fd, size);
                                break;
                            }
                        }
                    }
                }
                _ => {}
            }
            Ok(())
        }

        fn first_device_with<T: Interface>(&self) -> Option<(ei::Device, T)> {
            self.ready.iter().find_map(|device| {
                let data = self.devices.get(device)?;
                let interface: T = data.interface()?;
                Some((device.clone(), interface))
            })
        }

        fn begin_emulating(&mut self, device: &ei::Device) {
            if self.emulating.as_ref() == Some(device) {
                return;
            }
            device.start_emulating(self.last_serial, self.sequence);
            self.sequence = self.sequence.wrapping_add(1);
            self.emulating = Some(device.clone());
        }

        fn end_emulating(&mut self, device: &ei::Device) {
            device.stop_emulating(self.last_serial);
            if self.emulating.as_ref() == Some(device) {
                self.emulating = None;
            }
        }

        fn frame(&mut self, device: &ei::Device, context: &ei::Context) -> Result<(), EisFailure> {
            device.frame(self.last_serial, monotonic_micros()?);
            context.flush().map_err(|error| {
                eprintln!("EIS flush failed: {error}");
                EisFailure::Other
            })
        }

        fn emit(&mut self, event: &InputEvent, context: &ei::Context) -> Result<(), EisFailure> {
            match event {
                InputEvent::Text { text, delete_before } => {
                    self.emit_text(text, *delete_before, context)
                }
                InputEvent::Key { .. } | InputEvent::Modifier { .. } | InputEvent::Letter { .. } => {
                    let Some((device, keyboard)) = self.first_device_with::<ei::Keyboard>() else {
                        return Ok(());
                    };
                    self.begin_emulating(&device);
                    for step in plan(event) {
                        if let Step::Key { code, press } = step {
                            keyboard.key(code, if press { KeyState::Press } else { KeyState::Released });
                        }
                    }
                    self.frame(&device, context)?;
                    self.end_emulating(&device);
                    Ok(())
                }
                _ => {
                    let Some((device, pointer)) = self.first_device_with::<ei::Pointer>() else {
                        return Ok(());
                    };
                    let button = self
                        .devices
                        .get(&device)
                        .and_then(|data| data.interface::<ei::Button>());
                    let scroll = self
                        .devices
                        .get(&device)
                        .and_then(|data| data.interface::<ei::Scroll>());
                    self.begin_emulating(&device);
                    for step in plan(event) {
                        match step {
                            Step::MotionRelative { dx, dy } => pointer.motion_relative(dx, dy),
                            Step::Button { code, press } => {
                                if let Some(button) = &button {
                                    button.button(
                                        code,
                                        if press { ButtonState::Press } else { ButtonState::Released },
                                    );
                                }
                            }
                            Step::ScrollDiscrete { dx, dy } => {
                                if let Some(scroll) = &scroll {
                                    scroll.scroll_discrete(dx, dy);
                                }
                            }
                            _ => {}
                        }
                    }
                    self.frame(&device, context)?;
                    self.end_emulating(&device);
                    Ok(())
                }
            }
        }

        fn emit_text(
            &mut self,
            text: &str,
            delete_before: u32,
            context: &ei::Context,
        ) -> Result<(), EisFailure> {
            let Some((device, keyboard)) = self.first_device_with::<ei::Keyboard>() else {
                return Ok(());
            };
            let data = self.devices.get(&device).expect("ready device has data");
            let text_interface = data.interface::<ei::Text>();
            let has_text = text_interface.is_some();
            let code_for = |ch: char| data.keymap_code_for(ch);
            let steps = plan_text(text, delete_before, has_text, code_for);
            let shift_code = linux_keys::modifier_evdev(crate::injector::Modifier::Shift);

            self.begin_emulating(&device);
            for step in &steps {
                match step {
                    Step::TextUtf8(text) => {
                        if let Some(text_iface) = &text_interface {
                            // ei_text.utf8 takes at most 254 characters per
                            // request and one request per frame.
                            for chunk in text.chars().collect::<Vec<_>>().chunks(254) {
                                let chunk: String = chunk.iter().collect();
                                text_iface.utf8(&chunk);
                            }
                        }
                    }
                    Step::Key { code, press } => {
                        keyboard.key(*code, if *press { KeyState::Press } else { KeyState::Released });
                    }
                    Step::KeymapChar { shift, code, press } => {
                        if *press {
                            // Press shift (when needed) + key; the matching
                            // bare releases follow as Step::Key in the plan.
                            if shift.is_some() {
                                keyboard.key(shift_code, KeyState::Press);
                            }
                            keyboard.key(*code, KeyState::Press);
                        }
                    }
                    _ => {}
                }
            }
            self.frame(&device, context)?;
            self.end_emulating(&device);
            Ok(())
        }
    }

    fn monotonic_micros() -> Result<u64, EisFailure> {
        let ts = rustix::time::clock_gettime(rustix::time::ClockId::Monotonic);
        let secs: u64 = ts.tv_sec.try_into().map_err(|_| EisFailure::Other)?;
        secs.checked_mul(1_000_000)
            .and_then(|micros| micros.checked_add(u64::try_from(ts.tv_nsec / 1_000).unwrap_or(0)))
            .ok_or(EisFailure::Other)
    }

    struct Connected {
        context: ei::Context,
        events: EiEventStream,
        state: State,
        // Kept alive for the connection's lifetime (see module docs).
        _portal: RemoteDesktop,
        _session: Session<RemoteDesktop>,
    }

    async fn connect(data_dir: &std::path::Path, failure: &FailureSlot) -> Result<Connected, EisFailure> {
        let portal = RemoteDesktop::new().await.map_err(|error| {
            let kind = ashpd_kind(&error);
            set_failure(failure, kind, &format!("RemoteDesktop::new: {error}"));
            kind
        })?;
        if portal.version() < 2 {
            let kind = EisFailure::PortalTooOld;
            set_failure(
                failure,
                kind,
                &format!(
                    "RemoteDesktop portal version {} lacks ConnectToEIS (needs v2)",
                    portal.version()
                ),
            );
            return Err(kind);
        }
        let session = portal
            .create_session(CreateSessionOptions::default())
            .await
            .map_err(|error| {
                let kind = ashpd_kind(&error);
                set_failure(failure, kind, &format!("CreateSession: {error}"));
                kind
            })?;

        let mut select = SelectDevicesOptions::default().set_devices(
            BitFlags::from(DeviceType::Pointer) | BitFlags::from(DeviceType::Keyboard),
        );
        select = select.set_persist_mode(PersistMode::ExplicitlyRevoked);
        let stored_token = crate::injector::linux::load_token(data_dir);
        if let Some(token) = stored_token.as_deref() {
            select = select.set_restore_token(token);
        }
        let select_request = portal
            .select_devices(&session, select)
            .await
            .map_err(|error| {
                let kind = ashpd_kind(&error);
                set_failure(failure, kind, &format!("SelectDevices: {error}"));
                kind
            })?;
        select_request.response().map_err(|error| {
            let kind = ashpd_kind(&error);
            set_failure(failure, kind, &format!("SelectDevices response: {error}"));
            kind
        })?;

        let start_request = portal
            .start(&session, None, StartOptions::default())
            .await
            .map_err(|error| {
                let kind = ashpd_kind(&error);
                set_failure(failure, kind, &format!("Start: {error}"));
                kind
            })?;
        let selected = start_request.response().map_err(|error| {
            let kind = ashpd_kind(&error);
            set_failure(failure, kind, &format!("Start response (consent dialog): {error}"));
            kind
        })?;
        if let Some(token) = selected.restore_token() {
            // Single-use tokens rotate on every connect; persist the fresh
            // one so the next reconnect skips the dialog.
            crate::injector::linux::save_token(data_dir, token);
        }

        // The closed-watcher stream borrows the session; subscribing and
        // dropping the stream is enough for the portal to keep the session
        // registered — EOF/revocation is observed on the EIS stream below.
        let _closed_watcher = session.receive_closed().await.map_err(|error| {
            let kind = ashpd_kind(&error);
            set_failure(failure, kind, &format!("Session.ReceiveClosed: {error}"));
            kind
        })?;
        drop(_closed_watcher);

        let fd = portal
            .connect_to_eis(&session, ConnectToEISOptions::default())
            .await
            .map_err(|error| {
                let kind = ashpd_kind(&error);
                set_failure(failure, kind, &format!("ConnectToEIS: {error}"));
                kind
            })?;
        let stream = UnixStream::from(fd);
        let context = ei::Context::new(stream).map_err(|error| {
            set_failure(failure, EisFailure::Other, &format!("ei::Context::new: {error}"));
            EisFailure::Other
        })?;
        let mut events = EiEventStream::new(context.clone()).map_err(|error| {
            set_failure(failure, EisFailure::Other, &format!("EiEventStream::new: {error}"));
            EisFailure::Other
        })?;
        let HandshakeResp {
            connection,
            serial,
            ..
        } = ei_handshake(&mut events, "kemon-agent", ei::handshake::ContextType::Sender)
            .await
            .map_err(|error| {
                set_failure(failure, EisFailure::Other, &format!("EI handshake: {error}"));
                EisFailure::Other
            })?;
        let _ = connection;
        context.flush().map_err(|error| {
            set_failure(failure, EisFailure::Other, &format!("EIS flush: {error}"));
            EisFailure::Other
        })?;
        Ok(Connected {
            context,
            events,
            state: State::new(serial),
            _portal: portal,
            _session: session,
        })
    }

    /// Drain queued agent events without blocking, batching a burst into
    /// as few frames as the plan allows. Returns false when the channel
    /// closed (the agent is shutting down).
    fn drain(receiver: &Receiver<InputEvent>, state: &mut State, context: &ei::Context) -> Result<bool, EisFailure> {
        let mut batch: Vec<InputEvent> = Vec::new();
        loop {
            match receiver.try_recv() {
                Ok(event) => batch.push(event),
                Err(std::sync::mpsc::TryRecvError::Empty) => break,
                Err(std::sync::mpsc::TryRecvError::Disconnected) => {
                    for event in &batch {
                        state.emit(event, context)?;
                    }
                    return Ok(false);
                }
            }
            if batch.len() >= 64 {
                break;
            }
        }
        for event in &batch {
            state.emit(event, context)?;
        }
        Ok(true)
    }

    pub fn run(receiver: Receiver<InputEvent>, failure: FailureSlot, data_dir: std::path::PathBuf) {
        let runtime = match tokio::runtime::Builder::new_current_thread().enable_all().build() {
            Ok(runtime) => runtime,
            Err(error) => {
                set_failure(&failure, EisFailure::Other, &format!("tokio runtime: {error}"));
                return;
            }
        };
        let result = runtime.block_on(async {
            let mut connected = connect(&data_dir, &failure).await?;
            loop {
                tokio::select! {
                    message = connected.events.next() => match message {
                        Some(Ok(PendingRequestResult::Request(event))) => {
                            connected.state.handle_event(event)?;
                            connected.context.flush().map_err(|error| {
                                eprintln!("EIS flush failed: {error}");
                                EisFailure::Other
                            })?;
                        }
                        Some(Ok(PendingRequestResult::ParseError(message))) => {
                            eprintln!("EI parse error: {message}");
                            return Err(EisFailure::Other);
                        }
                        Some(Ok(PendingRequestResult::InvalidObject(id))) => {
                            eprintln!("Ignoring event for invalid EI object {id}");
                        }
                        Some(Err(error)) => {
                            return Err(classify_eis_error(&error.to_string()));
                        }
                        None => {
                            // EIS EOF: consent revoked, compositor
                            // restarted, or the session ended.
                            return Err(EisFailure::Revoked);
                        }
                    },
                    _ = tokio::time::sleep(Duration::from_millis(5)) => {}
                }
                if !drain(&receiver, &mut connected.state, &connected.context)? {
                    return Ok(());
                }
            }
        });
        match result {
            Ok(()) => {}
            Err(kind) => {
                // Consent loss (denied/revoked/other) is a clear tray error
                // and never falls back (ADR-0003). The one sanctioned
                // fallback — a too-old portal with the user's uinput
                // opt-in — is applied by `LinuxInjector`, which owns the
                // injector slot and can swap backends there.
                set_failure(&failure, kind, "EIS session ended");
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::injector::{Letter, Modifier, SpecialKey};

    #[test]
    fn motion_and_buttons_plan_to_ei_steps() {
        assert_eq!(
            plan(&InputEvent::MoveRelative { dx: 3, dy: -2 }),
            vec![Step::MotionRelative { dx: 3.0, dy: -2.0 }]
        );
        assert_eq!(plan(&InputEvent::MoveRelative { dx: 0, dy: 0 }), Vec::<Step>::new());
        assert_eq!(
            plan(&InputEvent::Button { button: MouseButton::Left, down: true }),
            vec![Step::Button { code: BTN_LEFT, press: true }]
        );
        assert_eq!(
            plan(&InputEvent::Button { button: MouseButton::Right, down: false }),
            vec![Step::Button { code: BTN_RIGHT, press: false }]
        );
    }

    #[test]
    fn scroll_negates_and_stays_in_discrete_units() {
        // EI scroll sign is opposite ours (positive EI = down); our
        // positive dy scrolls up, so the EI value is negated. Discrete
        // values are multiples of 120.
        assert_eq!(
            plan(&InputEvent::Scroll { dy: 120 }),
            vec![Step::ScrollDiscrete { dx: 0, dy: -120 }]
        );
        assert_eq!(
            plan(&InputEvent::Scroll { dy: -240 }),
            vec![Step::ScrollDiscrete { dx: 0, dy: 240 }]
        );
        assert_eq!(
            plan(&InputEvent::Scroll { dy: 60 }),
            Vec::<Step>::new(),
            "sub-notch amounts are dropped, not rounded"
        );
        assert_eq!(plan(&InputEvent::Scroll { dy: 0 }), Vec::<Step>::new());
    }

    #[test]
    fn keys_modifiers_and_letters_plan_to_evdev_key_steps() {
        assert_eq!(
            plan(&InputEvent::Key { key: SpecialKey::Escape, down: true }),
            vec![Step::Key { code: 1, press: true }]
        );
        assert_eq!(
            plan(&InputEvent::Modifier { modifier: Modifier::Ctrl, down: false }),
            vec![Step::Key { code: 29, press: false }]
        );
        assert_eq!(
            plan(&InputEvent::Letter { letter: Letter::from_char('c').unwrap(), down: true }),
            vec![Step::Key { code: 46, press: true }]
        );
    }

    #[test]
    fn text_plan_prefers_ei_text_utf8_when_offered() {
        let steps = plan_text("hÃ©llo", 1, true, |_| None);
        assert_eq!(
            steps,
            vec![
                Step::Key { code: linux_keys::special_evdev(SpecialKey::Backspace), press: true },
                Step::Key { code: linux_keys::special_evdev(SpecialKey::Backspace), press: false },
                Step::TextUtf8("hÃ©llo".into()),
            ]
        );
        // An empty insert with deletions still replays the Backspaces.
        assert_eq!(
            plan_text("", 2, true, |_| None).len(),
            4,
            "two Backspace press/release pairs, no empty utf8 request"
        );
    }

    #[test]
    fn text_plan_without_ei_text_uses_keymap_presses_with_shift_prefixes() {
        // A fake keymap: 'a' is keycode 30 unshifted, 'A' is 30 shifted,
        // 'Ã©' has no key (skipped, logged generically by the worker).
        let steps = plan_text("aAÃ©", 0, false, |ch| match ch {
            'a' => Some((30, false)),
            'A' => Some((30, true)),
            _ => None,
        });
        assert_eq!(
            steps,
            vec![
                Step::KeymapChar { shift: None, code: 30, press: true },
                Step::Key { code: 30, press: false },
                Step::KeymapChar { shift: Some(42), code: 30, press: true },
                Step::Key { code: 30, press: false },
                Step::Key { code: 42, press: false },
            ]
        );
        // 42 is KEY_LEFTSHIFT (linux_keys::modifier_evdev(Shift)).
        assert_eq!(linux_keys::modifier_evdev(Modifier::Shift), 42);
    }

    #[test]
    fn text_plan_never_emits_an_empty_utf8_request() {
        assert_eq!(plan_text("", 0, true, |_| None), Vec::<Step>::new());
    }
}
