//! FR-12 Wayland injection: the RemoteDesktop portal v2 (`ConnectToEIS`)
//! with the pure-Rust `reis` EIS client (SPEC section 7, ADR-0003). The
//! agent does not link C libei. Once the EIS connection is established,
//! input goes exclusively through EIS; a denied or revoked consent is a
//! clear tray error and never silently falls back to `uinput`.
//!
//! The event-to-EI-steps plan is a pure function (unit-tested without a
//! compositor); the worker thread owns the portal session, the EIS
//! connection and the event pump. The injector handle only queues events
//! and reads the live failure for the tray status.

use crate::injector::linux::{classify_eis_error, EisFailure};
use crate::injector::linux_keys;
use crate::injector::Letter;
use crate::injector::{InputEvent, InputInjector, MouseButton, SpecialKey};

/// evdev button codes (`linux/input-event-codes.h`), which EI buttons use.
pub const BTN_LEFT: u32 = 0x110;
pub const BTN_RIGHT: u32 = 0x111;

/// One EI step for one accepted [`InputEvent`], expressed as data so the
/// plan can be verified without a compositor. The worker translates each
/// step into the matching `reis` call inside one emulation frame.
#[derive(Clone, PartialEq)]
pub enum Step {
    /// `ei_pointer.motion_relative`
    MotionRelative { dx: f32, dy: f32 },
    /// `ei_button.button`
    Button { code: u32, press: bool },
    /// `ei_scroll.scroll_discrete` (values are fractions/multiples of 120).
    ScrollDiscrete { dx: i32, dy: i32 },
    /// `ei_keyboard.key` with an evdev keycode -- used when the keymap
    /// lookup has no entry (a keymap change does not alter a press that is
    /// already down).
    Key { code: u32, press: bool },
    /// `ei_text.utf8` -- the preferred text path where the compositor
    /// offers `ei_text` (libei 1.6+).
    TextUtf8(String),
    /// A keymap character press. `shift` is the shift keycode to press
    /// first (the matching bare releases follow as `Step::Key`), or `None`
    /// for an unshifted character.
    KeymapChar { shift: Option<u32>, code: u32 },
    /// A character the keymap cannot produce: skipped, counted and logged
    /// generically by the worker (never the character itself).
    UntypeableChar,
}

impl std::fmt::Debug for Step {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Step::MotionRelative { dx, dy } => f
                .debug_struct("MotionRelative")
                .field("dx", dx)
                .field("dy", dy)
                .finish(),
            Step::Button { code, press } => f
                .debug_struct("Button")
                .field("code", code)
                .field("press", press)
                .finish(),
            Step::ScrollDiscrete { dx, dy } => f
                .debug_struct("ScrollDiscrete")
                .field("dx", dx)
                .field("dy", dy)
                .finish(),
            Step::Key { code, press } => f
                .debug_struct("Key")
                .field("code", code)
                .field("press", press)
                .finish(),
            // Typed text must never reach a log line, even via `{:?}`.
            Step::TextUtf8(_) => f.debug_tuple("TextUtf8").field(&"<redacted>").finish(),
            Step::KeymapChar { shift, code } => f
                .debug_struct("KeymapChar")
                .field("shift", shift)
                .field("code", code)
                .finish(),
            Step::UntypeableChar => f.debug_tuple("UntypeableChar").finish(),
        }
    }
}

/// Scroll accumulation lives in [`crate::injector::ScrollAccumulator`]
/// (shared with the XTest backend, which has the same whole-notch-only
/// constraint): the Phone's sub-notch wheel-unit stream must accumulate
/// across events instead of truncating per event (the issue #13 GNOME
/// Wayland lab failure, and the same code shape on X11).
pub use crate::injector::{ScrollAccumulator, WHEEL_DELTA};

/// What a device lifecycle event means for readiness (EI protocol,
/// `ei_device`): `done` only completes interface setup; at version 3+ it
/// also prompts the sender's `ready` request. The device becomes usable
/// only on `resumed` (whose serial `start_emulating` must use), and
/// `paused` makes it unusable again. Pure, so the rule is unit-tested
/// without a compositor.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Readiness {
    /// Usable for emulation from now on.
    Ready,
    /// Not usable (still setting up, or paused).
    NotReady,
}

/// The readiness change for one `ei_device` lifecycle event.
pub fn readiness_after(event: DeviceLifecycle, _version: u32, _currently_ready: bool) -> Readiness {
    match event {
        // Done completes setup only; it never readies a device at any
        // version (v3+ additionally sends the ready request, which this
        // worker keeps doing -- see `worker::State::handle_event`).
        DeviceLifecycle::Done => Readiness::NotReady,
        DeviceLifecycle::Resumed => Readiness::Ready,
        DeviceLifecycle::Paused => Readiness::NotReady,
        DeviceLifecycle::Destroyed => Readiness::NotReady,
    }
}

/// One `ei_device` lifecycle event, in platform-neutral terms.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DeviceLifecycle {
    Done,
    Resumed,
    Paused,
    Destroyed,
}

/// The bind mask for an `ei_seat`: the binary OR of every capability mask
/// the seat advertised (EI protocol: "The client may apply the binary OR
/// operation onto these bitmasks in ei_seat.bind"). Pure, so the rule is
/// unit-tested without a compositor.
///
/// Binding each capability separately -- one `bind` per `capability`
/// event -- is a bug: each bind *replaces* the previously bound set, and
/// the EIS implementation may remove devices for dropped capabilities.
/// On GNOME the keyboard capability arrives last, so the pointer device
/// was bound and immediately un-bound and never became usable (issue #13
/// lab: keyboard injection works, touchpad movement does not).
pub fn seat_bind_mask(capability_masks: impl IntoIterator<Item = u64>) -> u64 {
    capability_masks
        .into_iter()
        .fold(0u64, |mask, next| mask | next)
}

/// The EI steps for one scroll event through the cross-event
/// [`ScrollAccumulator`]: sub-notch travel is retained between events
/// instead of being truncated away (the accumulator is what the worker
/// owns; this wrapper keeps the seam testable as one pure function).
pub fn plan_scroll(acc: &mut ScrollAccumulator, dy: i32) -> Vec<Step> {
    let notches = acc.push(i64::from(dy));
    if notches == 0 {
        Vec::new()
    } else {
        vec![Step::ScrollDiscrete {
            dx: 0,
            dy: (-notches * WHEEL_DELTA) as i32,
        }]
    }
}

/// The EI steps for one event. Text goes through [`plan_text`] instead,
/// which needs the live keymap. Scroll events planned here are stateless
/// (whole notches only); the worker routes scrolls through
/// [`plan_scroll`] with its accumulator.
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
            // Whole notches only; the sub-notch remainder is carried by
            // the worker's `ScrollAccumulator` (see `plan_scroll`). EI
            // scroll signs are opposite to ours: positive dy (scroll up)
            // is negative in EI (Mutter/KWin: CLUTTER_SCROLL_UP is dy<0).
            let notches = i64::from(*dy) / WHEEL_DELTA;
            if notches == 0 {
                Vec::new()
            } else {
                vec![Step::ScrollDiscrete {
                    dx: 0,
                    dy: (-notches * WHEEL_DELTA) as i32,
                }]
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
/// keymap cannot produce are skipped; the worker counts and logs the skip
/// generically, never the text (SPEC section 12).
///
/// Text through `ei_text` is chunked at 254 characters (the protocol limit)
/// into one step per frame, because a frame may carry only one utf8 request.
pub fn plan_text(
    text: &str,
    delete_before: u32,
    has_text_interface: bool,
    keymap_code: impl Fn(char) -> Option<(u32, bool)>,
) -> Vec<Step> {
    let backspace = linux_keys::special_evdev(SpecialKey::Backspace);
    let mut out = Vec::new();
    for _ in 0..delete_before {
        out.push(Step::Key {
            code: backspace,
            press: true,
        });
        out.push(Step::Key {
            code: backspace,
            press: false,
        });
    }
    if has_text_interface {
        for chunk in text.chars().collect::<Vec<_>>().chunks(254) {
            out.push(Step::TextUtf8(chunk.iter().collect::<String>()));
        }
        return out;
    }
    for ch in text.chars() {
        let Some((code, needs_shift)) = keymap_code(ch) else {
            out.push(Step::UntypeableChar);
            continue;
        };
        let shift =
            needs_shift.then_some(linux_keys::modifier_evdev(crate::injector::Modifier::Shift));
        out.push(Step::KeymapChar { shift, code });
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
/// session ends (denied/revoked/other). Issue #25 (Q29): the tray's
/// "Request input permission again" permission requests in-process — the worker
/// restarts its connect cycle — so no agent restart is needed; the
/// restart behaviour remains the manual fallback (QR item 2 recovery).
pub type FailureSlot = std::sync::Arc<std::sync::Mutex<Option<EisFailure>>>;

/// Issue #25 (Q29): a permission request request for the EIS worker. Sent by the
/// tray's "Request input permission again" action while the worker is
/// idle after a denial/revocation: the worker clears the failure and
/// restarts `connect()` (a fresh portal session — consent is re-granted
/// in the dialog, never silently resumed from a revoked token).
#[cfg(target_os = "linux")]
pub type PermissionRequestChannel = (std::sync::mpsc::Sender<()>, std::sync::mpsc::Receiver<()>);

/// Build a fresh permission request channel (Linux handle + worker ends).
#[cfg(target_os = "linux")]
pub fn permission_request_channel() -> PermissionRequestChannel {
    std::sync::mpsc::channel()
}

/// The EIS injector handle behind the seam. `inject` queues only while the
/// EIS connection is live; events arriving before consent completes are
/// discarded (stale cursor deltas or key presses must never be replayed
/// after the dialog closes -- SPEC section 8). The worker thread owns
/// everything else. The handle/queue exist on every platform (the pure
/// plan is tested everywhere); the worker thread only spawns on Linux,
/// where the portal crates live.
#[cfg(target_os = "linux")]
pub struct EisInjector {
    sender: std::sync::mpsc::Sender<InputEvent>,
    permission_request: std::sync::mpsc::Sender<()>,
    failure: FailureSlot,
    /// Set by the worker once the EIS handshake is done and devices are
    /// announced; until then `inject` drops events rather than queueing
    /// them into a stale replay.
    connected: std::sync::Arc<std::sync::atomic::AtomicBool>,
}

#[cfg(not(target_os = "linux"))]
pub struct EisInjector {
    failure: FailureSlot,
    connected: std::sync::Arc<std::sync::atomic::AtomicBool>,
}

impl EisInjector {
    /// Spawn the worker. Portal consent happens there (it can block on the
    /// user's dialog), so this constructor never blocks the caller.
    #[cfg(target_os = "linux")]
    pub fn new(data_dir: &std::path::Path) -> Self {
        let (sender, receiver) = std::sync::mpsc::channel::<InputEvent>();
        let (permission_tx, permission_rx) = permission_request_channel();
        let failure: FailureSlot = std::sync::Arc::new(std::sync::Mutex::new(None));
        let connected = std::sync::Arc::new(std::sync::atomic::AtomicBool::new(false));
        let worker_failure = failure.clone();
        let worker_connected = connected.clone();
        let dir = data_dir.to_path_buf();
        std::thread::spawn(move || {
            worker::run(
                receiver,
                permission_rx,
                worker_failure,
                worker_connected,
                dir,
            );
        });
        Self {
            sender,
            permission_request: permission_tx,
            failure,
            connected,
        }
    }

    /// Off Linux there is no portal to consent to; the handle exists so the
    /// pure plan compiles and is tested everywhere.
    #[cfg(not(target_os = "linux"))]
    pub fn new(_data_dir: &std::path::Path) -> Self {
        Self {
            failure: std::sync::Arc::new(std::sync::Mutex::new(None)),
            connected: std::sync::Arc::new(std::sync::atomic::AtomicBool::new(false)),
        }
    }

    /// The live failure class, for the tray status line.
    pub fn failure(&self) -> Option<EisFailure> {
        *self.failure.lock().unwrap()
    }
}

impl InputInjector for EisInjector {
    fn backend_label(&self) -> &'static str {
        "RemoteDesktop portal EIS (Wayland)"
    }

    fn inject(&self, event: InputEvent) {
        // Ppermission request events are discarded, never replayed (SPEC section
        // 8): they were aimed at whatever had focus during the dialog.
        if !self.connected.load(std::sync::atomic::Ordering::Relaxed) {
            return;
        }
        // Non-blocking queue: movement arrives at up to 120 updates/s and
        // the worker batches frames. A dead worker means the failure slot
        // already explains why.
        #[cfg(target_os = "linux")]
        let _ = self.sender.send(event);
        #[cfg(not(target_os = "linux"))]
        let _ = event;
    }

    fn status_error(&self) -> Option<String> {
        self.failure().map(|failure| failure.tray_message())
    }

    fn request_permission_again(&self) {
        // Issue #25 (Q29): hand the worker a permission request request. The
        // worker thread is the only place the portal lives; the tray
        // never blocks on the dialog. If the worker is busy in a live
        // session the request is consumed at its next idle point (and
        // harmlessly restarts a healthy connect — the dialog only
        // re-prompts when consent was actually lost).
        #[cfg(target_os = "linux")]
        {
            let _ = self.permission_request.send(());
        }
        #[cfg(not(target_os = "linux"))]
        {
            // No portal off Linux: nothing to re-request.
        }
    }
}

/// The EIS worker: portal session -> EIS connection -> event pump. Lives on
/// its own thread because the portal consent dialog and the EIS event
/// stream are both blocking/async boundaries the agent must not stall on.
/// The portal session handle stays alive in this scope for the whole
/// connection (dropping it ends the EIS session -- the cua-driver gotcha).
/// Linux-only: the portal/reis crates are target-scoped, so the pure plan
/// above compiles (and is tested) everywhere but the worker only on Linux.
#[cfg(target_os = "linux")]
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
            // The RemoteDesktop portal is unreachable/absent on this
            // compositor (no frontend installed, name not owned, no bus):
            // the SPEC §13.7 "without portal v2" case, where the opt-in
            // uinput fallback is the sanctioned path.
            AshpdError::PortalNotFound(_) | AshpdError::IO(_) | AshpdError::Zbus(_) => {
                EisFailure::PortalTooOld
            }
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
                    let syms = keymap.key_get_syms_by_level(xkb::Keycode::new(raw), 0, level);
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
        /// Per-seat advertised capability masks, OR-ed into one bind on
        /// `ei_seat.done` (see `super::seat_bind_mask`).
        seat_masks: HashMap<ei::Seat, u64>,
        devices: HashMap<ei::Device, DeviceData>,
        /// Devices usable for emulation: ready only after `resumed` (see
        /// `super::readiness_after`), never on `done` at any version.
        ready: Vec<ei::Device>,
        last_serial: u32,
        sequence: u32,
        /// Devices currently inside a start/stop emulation pair. Emulation
        /// stays open across events (held keys/buttons/modifiers therefore
        /// never cross a boundary); it closes only when the device pauses
        /// or is destroyed, or the connection ends.
        emulating: Vec<ei::Device>,
        /// One-shot diagnostic for pointer input with no ready device.
        pointer_warned: bool,
        /// Cross-event sub-notch scroll remainder (see
        /// `super::ScrollAccumulator`): the Phone's continuous wheel
        /// units must accumulate to whole EI steps, never truncate
        /// per-event.
        scroll_acc: ScrollAccumulator,
        /// One-shot diagnostic for a pointer device without `ei_scroll`.
        scroll_warned: bool,
    }

    impl State {
        fn new(last_serial: u32) -> Self {
            Self {
                seat_masks: HashMap::new(),
                devices: HashMap::new(),
                ready: Vec::new(),
                last_serial,
                sequence: 0,
                emulating: Vec::new(),
                pointer_warned: false,
                scroll_acc: ScrollAccumulator::default(),
                scroll_warned: false,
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
                        // Accumulate only: a bind replaces the bound set,
                        // so binding per-capability un-binds the previous
                        // ones (the pointer device vanished on GNOME when
                        // the keyboard capability bound after it).
                        *self.seat_masks.entry(seat).or_insert(0) |= mask;
                    }
                    ei::seat::Event::Done => {
                        // The capability burst is complete: bind the union
                        // of everything the seat advertised, once.
                        let mask = self.seat_masks.get(&seat).copied().unwrap_or(0);
                        if mask != 0 {
                            seat.bind(mask);
                        }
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
                            // Done completes interface setup only: at v3+
                            // it also prompts our `ready` request, which
                            // asks the compositor to resume the device.
                            // The device is NOT usable yet (any version):
                            // only the following Resumed readies it.
                            if device.version() >= 3 {
                                device.ready();
                            }
                            self.apply_readiness(&device, DeviceLifecycle::Done);
                        }
                        ei::device::Event::Resumed { serial } => {
                            // The serial start_emulating must use.
                            self.last_serial = serial;
                            self.apply_readiness(&device, DeviceLifecycle::Resumed);
                        }
                        ei::device::Event::Paused { serial } => {
                            self.last_serial = serial;
                            self.apply_readiness(&device, DeviceLifecycle::Paused);
                            self.emulating.retain(|emulating| emulating != &device);
                        }
                        _ => {}
                    }
                }
                ei::Event::Keyboard(keyboard, request) => {
                    if let ei::keyboard::Event::Keymap {
                        keymap: fd, size, ..
                    } = request
                    {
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

        /// Apply the [`super::readiness_after`] rule to one device: only
        /// `resumed` readies it (at any interface version); `done` never
        /// does; `paused` removes it again.
        fn apply_readiness(&mut self, device: &ei::Device, event: DeviceLifecycle) {
            let currently_ready = self.ready.contains(device);
            match readiness_after(event, device.version(), currently_ready) {
                Readiness::Ready => {
                    if !currently_ready {
                        self.ready.push(device.clone());
                        self.pointer_warned = false;
                    }
                }
                Readiness::NotReady => {
                    self.ready.retain(|ready| ready != device);
                    // A device pause/drop ends any scroll gesture in
                    // flight: drop the retained sub-notch remainder rather
                    // than letting it fire against a later device.
                    self.scroll_acc = ScrollAccumulator::default();
                    self.scroll_warned = false;
                }
            }
        }

        fn first_device_with<T: Interface>(&self) -> Option<(ei::Device, T)> {
            self.ready.iter().find_map(|device| {
                let data = self.devices.get(device)?;
                let interface: T = data.interface()?;
                Some((device.clone(), interface))
            })
        }

        fn begin_emulating(&mut self, device: &ei::Device) {
            if self.emulating.contains(device) {
                return;
            }
            device.start_emulating(self.last_serial, self.sequence);
            self.sequence = self.sequence.wrapping_add(1);
            self.emulating.push(device.clone());
        }

        /// Close every open emulation (connection end / shutdown) so the
        /// compositor resets the device to neutral, releasing held input.
        fn end_all_emulating(&mut self) {
            let devices = std::mem::take(&mut self.emulating);
            for device in &devices {
                device.stop_emulating(self.last_serial);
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
                InputEvent::Text {
                    text,
                    delete_before,
                } => self.emit_text(text, *delete_before, context),
                InputEvent::Key { .. }
                | InputEvent::Modifier { .. }
                | InputEvent::Letter { .. } => {
                    let Some((device, keyboard)) = self.first_device_with::<ei::Keyboard>() else {
                        return Ok(());
                    };
                    self.begin_emulating(&device);
                    for step in plan(event) {
                        if let Step::Key { code, press } = step {
                            keyboard.key(
                                code,
                                if press {
                                    KeyState::Press
                                } else {
                                    KeyState::Released
                                },
                            );
                        }
                    }
                    self.frame(&device, context)?;
                    Ok(())
                }
                _ => {
                    let Some((device, pointer)) = self.first_device_with::<ei::Pointer>() else {
                        // No ready pointer device: movement/scroll/clicks
                        // have nowhere to go. Log once (rate-limited by the
                        // ready-set check itself -- this only fires while no
                        // pointer device is ready, and the first such event
                        // is the one that matters) instead of dropping
                        // silently, which is how the issue #13 lab failure
                        // hid. `InputEvent`'s Debug redacts text (SPEC §12).
                        if !self.pointer_warned {
                            self.pointer_warned = true;
                            eprintln!(
                                "no ready EIS pointer device; dropping pointer input \
                                 (seat capabilities bound: {:#x})",
                                self.seat_masks.values().fold(0u64, |a, b| a | b)
                            );
                        }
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
                    let steps = match event {
                        // Scroll goes through the cross-event accumulator:
                        // sub-notch travel must survive between events
                        // (the stateless plan would truncate it away --
                        // the issue #13 GNOME lab scroll failure).
                        InputEvent::Scroll { dy } => plan_scroll(&mut self.scroll_acc, *dy),
                        _ => plan(event),
                    };
                    for step in steps {
                        match step {
                            Step::MotionRelative { dx, dy } => pointer.motion_relative(dx, dy),
                            Step::Button { code, press } => {
                                if let Some(button) = &button {
                                    button.button(
                                        code,
                                        if press {
                                            ButtonState::Press
                                        } else {
                                            ButtonState::Released
                                        },
                                    );
                                }
                            }
                            Step::ScrollDiscrete { dx, dy } => {
                                if let Some(scroll) = &scroll {
                                    scroll.scroll_discrete(dx, dy);
                                } else if !self.scroll_warned {
                                    // The ready pointer device has no
                                    // ei_scroll interface: scroll input has
                                    // nowhere to go on this compositor.
                                    // Visible once (generic; no payload
                                    // data) instead of a silent drop.
                                    self.scroll_warned = true;
                                    eprintln!(
                                        "no ei_scroll interface on the ready EIS pointer device; dropping scroll input"
                                    );
                                }
                            }
                            _ => {}
                        }
                    }
                    self.frame(&device, context)?;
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
            let mut skipped = 0usize;
            for step in &steps {
                match step {
                    Step::TextUtf8(text) => {
                        if let Some(text_iface) = &text_interface {
                            // One utf8 request per frame (plan_text already
                            // chunked at the 254-char limit, one step each).
                            text_iface.utf8(text);
                        }
                    }
                    Step::Key { code, press } => {
                        keyboard.key(
                            *code,
                            if *press {
                                KeyState::Press
                            } else {
                                KeyState::Released
                            },
                        );
                    }
                    Step::KeymapChar { shift, code } => {
                        // Press shift (when needed) + key; the matching
                        // bare releases follow as Step::Key in the plan.
                        if shift.is_some() {
                            keyboard.key(shift_code, KeyState::Press);
                        }
                        keyboard.key(*code, KeyState::Press);
                    }
                    Step::UntypeableChar => skipped += 1,
                    _ => {}
                }
                // Close the frame after each utf8 step so a long text
                // event spreads one request per frame, as the protocol
                // requires; the plain key steps share the following frame.
                if matches!(step, Step::TextUtf8(_)) {
                    self.frame(&device, context)?;
                }
            }
            if skipped > 0 {
                // Generic: never the characters themselves (SPEC section 12).
                eprintln!("skipped {skipped} character(s) the EIS keymap cannot type");
            }
            self.frame(&device, context)?;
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
        // Kept alive for the connection's lifetime (see module docs). The
        // `Session.Closed` watcher is created in `run` from `session` (it
        // borrows it) and selected alongside the EIS events there.
        _portal: RemoteDesktop,
        session: Session<RemoteDesktop>,
    }

    async fn connect(
        data_dir: &std::path::Path,
        failure: &FailureSlot,
    ) -> Result<Connected, EisFailure> {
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
            set_failure(
                failure,
                kind,
                &format!("Start response (consent dialog): {error}"),
            );
            kind
        })?;
        if let Some(token) = selected.restore_token() {
            // Single-use tokens rotate on every connect; persist the fresh
            // one so the next reconnect skips the dialog.
            crate::injector::linux::save_token(data_dir, token);
        }

        // The `Session.Closed` watcher is subscribed in `run` (it borrows
        // the session) so revocation is reported even if the EIS stream
        // lingers after the portal session closes.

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
            set_failure(
                failure,
                EisFailure::Other,
                &format!("ei::Context::new: {error}"),
            );
            EisFailure::Other
        })?;
        let mut events = EiEventStream::new(context.clone()).map_err(|error| {
            set_failure(
                failure,
                EisFailure::Other,
                &format!("EiEventStream::new: {error}"),
            );
            EisFailure::Other
        })?;
        let HandshakeResp {
            connection, serial, ..
        } = ei_handshake(
            &mut events,
            "kemon-agent",
            ei::handshake::ContextType::Sender,
        )
        .await
        .map_err(|error| {
            set_failure(
                failure,
                EisFailure::Other,
                &format!("EI handshake: {error}"),
            );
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
            session,
        })
    }

    /// Drain queued agent events without blocking, batching a burst into
    /// as few frames as the plan allows. Returns false when the channel
    /// closed (the agent is shutting down).
    fn drain(
        receiver: &Receiver<InputEvent>,
        state: &mut State,
        context: &ei::Context,
    ) -> Result<bool, EisFailure> {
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

    /// Run connect cycles until the agent drops the event channel.
    /// Issue #25 (Q29): after a failed cycle (denied/revoked), the worker
    /// **waits** instead of exiting — the tray's "Request input permission
    /// again" sends on `permission_request`, which clears the failure and starts a
    /// fresh `connect()` (the dialog re-prompts; consent is re-granted by
    /// the user, never silently resumed). The agent process never
    /// restarts for this (AC3).
    pub fn run(
        receiver: Receiver<InputEvent>,
        permission_request: std::sync::mpsc::Receiver<()>,
        failure: FailureSlot,
        connected_flag: std::sync::Arc<std::sync::atomic::AtomicBool>,
        data_dir: std::path::PathBuf,
    ) {
        let runtime = match tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
        {
            Ok(runtime) => runtime,
            Err(error) => {
                set_failure(
                    &failure,
                    EisFailure::Other,
                    &format!("tokio runtime: {error}"),
                );
                return;
            }
        };
        loop {
            // Do NOT clear the failure here (issue #25 review c3): the
            // tray error must stay visible while the portal dialog is
            // outstanding — clearing it on permission request would claim input
            // works before the user granted anything. The failure is
            // overwritten by the next `set_failure`, and cleared only
            // once a connection actually succeeds (below, after the
            // handshake — the earliest honest "input works" point).
            connected_flag.store(false, std::sync::atomic::Ordering::Relaxed);
            let result = runtime.block_on(async {
                let mut connected = connect(&data_dir, &failure).await?;
                // Revocation via the portal Session.Closed signal (selecting on
                // it alongside the EIS stream, so a lingering EIS socket cannot
                // hide a revoked consent).
                let mut closed = connected.session.receive_closed().await.map_err(|error| {
                    let kind = ashpd_kind(&error);
                    set_failure(&failure, kind, &format!("Session.ReceiveClosed: {error}"));
                    kind
                })?;
                // From here `inject()` queues: the handshake is done, and
                // events sent during the consent wait were already discarded.
                // Issue #25 (review c3): only now — consent granted, EIS
                // live — is the previous failure cleared.
                *failure.lock().unwrap() = None;
                connected_flag.store(true, std::sync::atomic::Ordering::Relaxed);
                loop {
                    tokio::select! {
                        _closed = closed.next() => {
                            // Portal session closed: consent revoked (or the
                            // session ended for another reason).
                            return Err(EisFailure::Revoked);
                        }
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
                        connected.state.end_all_emulating();
                        return Ok(());
                    }
                }
            });
            match result {
                Ok(()) => {
                    // The agent dropped the event channel (shutdown):
                    // stop the worker for good.
                    return;
                }
                Err(kind) => {
                    // A revoked/denied consent invalidates the persisted token:
                    // clear it so the next connect re-prompts instead of silently
                    // reusing a dead single-use token.
                    if matches!(kind, EisFailure::Denied | EisFailure::Revoked) {
                        crate::injector::linux::clear_token(&data_dir);
                    }
                    // Consent loss (denied/revoked/other) is a clear tray error
                    // and never falls back (ADR-0003). The one sanctioned
                    // fallback -- a too-old portal with the user's uinput
                    // opt-in -- is applied by `LinuxInjector`, which owns the
                    // injector slot and can swap backends there.
                    set_failure(&failure, kind, "EIS session ended");
                }
            }
            // Wait for the tray's permission request request (issue #25/Q29) or
            // shutdown (both channels close when the injector is dropped).
            // `recv` blocks this worker thread only — the tray, servers and
            // event queue are unaffected while consent is outstanding.
            match permission_request.recv() {
                Ok(()) => {
                    eprintln!("re-requesting Wayland input permission (tray action)");
                }
                Err(_) => return,
            }
            // Drain any further requests queued while we waited: one
            // fresh connect answers all of them.
            while permission_request.try_recv().is_ok() {}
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
        assert_eq!(
            plan(&InputEvent::MoveRelative { dx: 0, dy: 0 }),
            Vec::<Step>::new()
        );
        assert_eq!(
            plan(&InputEvent::Button {
                button: MouseButton::Left,
                down: true
            }),
            vec![Step::Button {
                code: BTN_LEFT,
                press: true
            }]
        );
        assert_eq!(
            plan(&InputEvent::Button {
                button: MouseButton::Right,
                down: false
            }),
            vec![Step::Button {
                code: BTN_RIGHT,
                press: false
            }]
        );
    }

    #[test]
    fn scroll_negates_and_stays_in_discrete_units() {
        // EI scroll sign is opposite ours (positive EI = down); our
        // positive dy scrolls up, so the EI value is negated. Discrete
        // values are multiples of 120. This stateless plan is now only
        // the per-event shape; the worker routes scrolls through the
        // cross-event accumulator (`plan_scroll`), because per-event
        // truncation dropped the Phone's sub-notch stream (see below).
        assert_eq!(
            plan(&InputEvent::Scroll { dy: 120 }),
            vec![Step::ScrollDiscrete { dx: 0, dy: -120 }]
        );
        assert_eq!(
            plan(&InputEvent::Scroll { dy: -240 }),
            vec![Step::ScrollDiscrete { dx: 0, dy: 240 }]
        );
        assert_eq!(
            plan(&InputEvent::Scroll { dy: 250 }),
            vec![Step::ScrollDiscrete { dx: 0, dy: -240 }],
            "250 truncates to two notches in the stateless plan"
        );
        assert_eq!(plan(&InputEvent::Scroll { dy: 0 }), Vec::<Step>::new());
    }

    #[test]
    fn scroll_accumulates_sub_notch_travel_across_events() {
        // Issue #13 GNOME lab: two-finger scroll never moved content.
        // The Phone sends wheel units continuously (120 per 48 px of
        // travel = 2.5 units/px; real batches carry a few units per
        // event), so nearly every event is sub-notch. The old per-event
        // `dy / 120` truncated them all to zero -- Windows SendInput
        // carries the fractions and the OS accumulates, which is why
        // scroll worked there. The remainder must carry across events.
        let mut acc = ScrollAccumulator::default();

        // A normal drag: 1 px of travel per flush (2-3 units/event,
        // sign included) must produce an EI step once ~48 events
        // accumulate, at the same average rate as Windows.
        let mut steps = Vec::new();
        for _ in 0..48 {
            steps.extend(plan_scroll(&mut acc, 3)); // 48 * 3 = 144 units
        }
        assert_eq!(
            steps,
            vec![Step::ScrollDiscrete { dx: 0, dy: -120 }],
            "144 units of travel yields exactly one notch, remainder retained"
        );
        assert_eq!(acc.remainder(), 24, "the sub-notch remainder survives");

        // Direction reversal cancels the remainder (toward-zero
        // truncation): the retained +24 is consumed by -24 of travel
        // before any step fires in the new direction.
        assert_eq!(plan_scroll(&mut acc, -24), Vec::<Step>::new());
        assert_eq!(acc.remainder(), 0);
        assert_eq!(
            plan_scroll(&mut acc, -96),
            Vec::<Step>::new(),
            "still sub-notch"
        );
        assert_eq!(
            plan_scroll(&mut acc, -24),
            vec![Step::ScrollDiscrete { dx: 0, dy: 120 }],
            "-120 accumulated makes one EI step in the opposite sign"
        );

        // Whole notches pass through immediately, as before.
        assert_eq!(
            plan_scroll(&mut acc, 120),
            vec![Step::ScrollDiscrete { dx: 0, dy: -120 }]
        );
        assert_eq!(plan_scroll(&mut acc, 0), Vec::<Step>::new());
    }

    #[test]
    fn scroll_accumulator_keeps_long_gestures_lossless() {
        // A long steady drag must emit exactly total/120 notches with
        // only the final remainder retained (no drift, no per-event loss).
        let mut acc = ScrollAccumulator::default();
        let mut total = 0i64;
        let mut emitted = 0i64;
        for _ in 0..2000 {
            for step in plan_scroll(&mut acc, 7) {
                if let Step::ScrollDiscrete { dy, .. } = step {
                    emitted += i64::from(dy);
                }
            }
            total += 7;
        }
        assert_eq!(total, 14_000);
        assert_eq!(
            -emitted,
            (total / WHEEL_DELTA) * WHEEL_DELTA,
            "every whole notch emitted"
        );
        assert_eq!(acc.remainder(), total % WHEEL_DELTA);
        assert_eq!(acc.remainder(), 80);
    }

    #[test]
    fn keys_modifiers_and_letters_plan_to_evdev_key_steps() {
        assert_eq!(
            plan(&InputEvent::Key {
                key: SpecialKey::Escape,
                down: true
            }),
            vec![Step::Key {
                code: 1,
                press: true
            }]
        );
        assert_eq!(
            plan(&InputEvent::Modifier {
                modifier: Modifier::Ctrl,
                down: false
            }),
            vec![Step::Key {
                code: 29,
                press: false
            }]
        );
        assert_eq!(
            plan(&InputEvent::Letter {
                letter: Letter::from_char('c').unwrap(),
                down: true
            }),
            vec![Step::Key {
                code: 46,
                press: true
            }]
        );
    }

    #[test]
    fn text_plan_prefers_ei_text_utf8_when_offered() {
        let steps = plan_text("hÃ©llo", 1, true, |_| None);
        assert_eq!(
            steps,
            vec![
                Step::Key {
                    code: linux_keys::special_evdev(SpecialKey::Backspace),
                    press: true
                },
                Step::Key {
                    code: linux_keys::special_evdev(SpecialKey::Backspace),
                    press: false
                },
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
        // U+00E9 has no key (an UntypeableChar step the worker counts/logs).
        let steps = plan_text("aA\u{e9}", 0, false, |ch| match ch {
            'a' => Some((30, false)),
            'A' => Some((30, true)),
            _ => None,
        });
        assert_eq!(
            steps,
            vec![
                Step::KeymapChar {
                    shift: None,
                    code: 30
                },
                Step::Key {
                    code: 30,
                    press: false
                },
                Step::KeymapChar {
                    shift: Some(42),
                    code: 30
                },
                Step::Key {
                    code: 30,
                    press: false
                },
                Step::Key {
                    code: 42,
                    press: false
                },
                Step::UntypeableChar,
            ]
        );
        // 42 is KEY_LEFTSHIFT (linux_keys::modifier_evdev(Shift)).
        assert_eq!(linux_keys::modifier_evdev(Modifier::Shift), 42);
    }

    #[test]
    fn text_plan_never_emits_an_empty_utf8_request() {
        assert_eq!(plan_text("", 0, true, |_| None), Vec::<Step>::new());
    }

    #[test]
    fn seat_bind_mask_ors_every_capability_into_one_bind() {
        // Issue #13 GNOME lab: keyboard injection worked but touchpad
        // movement did not. Root cause: the worker bound each capability
        // separately as the events arrived; each bind replaces the bound
        // set, so when the keyboard capability bound last, the pointer
        // device was un-bound and never announced ready. The EI rule is
        // one bind with the OR of all advertised masks (done after
        // ei_seat.done).
        assert_eq!(seat_bind_mask([]), 0, "no capabilities, no bind");
        assert_eq!(seat_bind_mask([0x1]), 0x1);
        assert_eq!(seat_bind_mask([0x1, 0x4]), 0x5, "pointer + keyboard");
        assert_eq!(
            seat_bind_mask([0x1, 0x4, 0x8]),
            0xd,
            "pointer + keyboard + touchscreen"
        );
        assert_eq!(
            seat_bind_mask([0x1, 0x2, 0x4, 0x8, 0x10, 0x20, 0x40]),
            0x7f,
            "every advertised capability survives into the single bind"
        );
        // Order does not matter -- the union is the union.
        assert_eq!(seat_bind_mask([0x4, 0x1]), seat_bind_mask([0x1, 0x4]));
    }

    #[test]
    fn done_alone_does_not_ready_a_pre_v3_device_resumed_does() {
        // FR-12 review finding: Done completes interface setup only. At
        // v1/v2 (GNOME/KDE announce ei_device v2) the device must NOT
        // become usable on Done -- only the Resumed event readies it, and
        // start_emulating then uses the Resumed serial. At v3+ Done
        // additionally sends the ready request, but still does not ready
        // the device itself.
        for version in [1u32, 2, 3, 4] {
            assert_eq!(
                readiness_after(DeviceLifecycle::Done, version, false),
                Readiness::NotReady,
                "Done must not ready a v{version} device",
            );
            // Even a mistakenly-ready device is un-readied by Done on the
            // next setup cycle (a fresh Done means fresh setup).
            assert_eq!(
                readiness_after(DeviceLifecycle::Done, version, true),
                Readiness::NotReady,
                "Done un-readies a v{version} device",
            );
            assert_eq!(
                readiness_after(DeviceLifecycle::Resumed, version, false),
                Readiness::Ready,
                "Resumed readies a v{version} device",
            );
            assert_eq!(
                readiness_after(DeviceLifecycle::Paused, version, true),
                Readiness::NotReady,
                "Paused removes a v{version} device from the ready set",
            );
        }
        // The full lifecycle: setup -> Done (not ready) -> Resumed (ready)
        // -> Paused (not ready) -> Resumed again (ready, new serial).
        let mut ready = false;
        ready = readiness_after(DeviceLifecycle::Done, 2, ready) == Readiness::Ready;
        assert!(!ready, "pre-v3 device is not ready after Done alone");
        ready = readiness_after(DeviceLifecycle::Resumed, 2, ready) == Readiness::Ready;
        assert!(ready, "pre-v3 device is ready after Resumed");
        ready = readiness_after(DeviceLifecycle::Paused, 2, ready) == Readiness::Ready;
        assert!(!ready, "Paused removes it from the ready set");
        ready = readiness_after(DeviceLifecycle::Resumed, 2, ready) == Readiness::Ready;
        assert!(ready, "a later Resumed readies it again");
        assert_eq!(
            readiness_after(DeviceLifecycle::Destroyed, 2, true),
            Readiness::NotReady,
        );
    }
}
