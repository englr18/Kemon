//! FR-03 TLS 1.3 control channel: drives the Pairing handshake and gates every
//! channel from an unpaired device. Pairing messages never reach the injector.
//!
//! Message handling is a pure seam (`handle_message`) — the TCP/rustls adapter
//! at the bottom only moves bytes in and out of it, so the protocol is tested
//! without sockets.

use crate::cert::Identity;
use crate::injector::{InputEvent, InputInjector, Letter, Modifier, MouseButton, SpecialKey};
use crate::movement;
use crate::pairing::{
    channel_gate, fingerprint, movement_key, verification_value, ChannelGate, MessageKind,
    PairedDevice, PairingAttempt, SubmitOutcome, ATTEMPT_TTL_MS, MAX_WRONG_CODES,
};
use crate::session::{SessionToken, SingleSession};
use base64::Engine as _;
use rustls::pki_types::{CertificateDer, PrivateKeyDer, UnixTime};
use rustls::server::danger::{ClientCertVerified, ClientCertVerifier};
use rustls::{DigitallySignedStruct, DistinguishedName, Error as TlsError, SignatureScheme};
use serde::{Deserialize, Serialize};
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::Duration;

pub const PROTOCOL_VERSION: u8 = 1;

/// Socket reads are polled, not given a hard 5-second deadline: a Pairing
/// Attempt lives for two minutes and the user may pause that whole time.
/// On a timeout we keep the connection while the attempt is still valid.
pub const READ_POLL_INTERVAL: Duration = Duration::from_millis(250);

/// Read timeout while the TLS handshake is driven to completion, before
/// the steady-state poll takes over. Generous on purpose: the poll
/// interval is a wakeup cadence, and a flight gap longer than it (VM
/// scheduling jitter) must never kill a connection mid-handshake -- the
/// issue #13 GNOME lab Session failure. Bounded so a peer that never
/// speaks cannot hold the serve thread forever.
pub const HANDSHAKE_READ_TIMEOUT: Duration = Duration::from_secs(30);

/// FR-06/§8: a live Session whose Phone stops heartbeating (every 2 s) for
/// this long is treated as lost even if its TCP socket stays open-but-dead,
/// so held keys/buttons are released instead of sticking. Spans several
/// missed heartbeats — one slow reply never ends a Session.
pub const SESSION_IDLE_TIMEOUT_MS: u128 = 10_000;

/// True when a connection that owns a Session has heard nothing from the
/// Phone for [SESSION_IDLE_TIMEOUT_MS]. Connections still pairing (no
/// Session token) never time out here: the two-minute Pairing Attempt
/// expiry governs them, however long the human pauses.
fn session_timed_out(token: Option<SessionToken>, last_seen_ms: u128, now: u128) -> bool {
    token.is_some() && now.saturating_sub(last_seen_ms) >= SESSION_IDLE_TIMEOUT_MS
}

/// True when a socket read error is just the poll tick expiring -- no data
/// arrived within [READ_POLL_INTERVAL], so the serve loop re-checks
/// Pause/revocation/expiry/idle conditions and keeps serving the same
/// connection.
///
/// The same timeout surfaces differently per platform: Windows reports
/// `ErrorKind::TimedOut`, Linux reports `ErrorKind::WouldBlock` (EAGAIN).
/// Before this was classified, the first idle poll after the pairing
/// dialog ended the Linux control connection (`control connection ended:
/// Io(WouldBlock)`) and the Phone's code submission failed with
/// `unexpected-reply` (issue #13, Fedora GNOME Wayland lab).
pub(crate) fn is_poll_timeout(error: &std::io::Error) -> bool {
    matches!(
        error.kind(),
        std::io::ErrorKind::TimedOut | std::io::ErrorKind::WouldBlock
    )
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(tag = "type", rename_all_fields = "camelCase")]
pub enum Inbound {
    #[serde(rename = "hello")]
    Hello {
        v: u8,
        display_name: String,
        phone_cert: String,
    },
    #[serde(rename = "submit")]
    Submit { v: u8, value: String },
    #[serde(rename = "confirm")]
    Confirm { v: u8 },
    #[serde(rename = "input")]
    Input { v: u8, payload: String },
    #[serde(rename = "resume")]
    Resume { v: u8 },
    #[serde(rename = "heartbeat")]
    Heartbeat { v: u8 },
    /// FR-11: the Phone revokes its own Paired Device on this PC. The PC
    /// deletes the entry and ends its Session immediately (same effect as a
    /// PC-side revocation); the Phone may pair again later with a fresh code.
    #[serde(rename = "revoke")]
    Revoke { v: u8 },
    /// Issue #23 (Q13): the Phone cancels the Pairing Attempt from the
    /// waiting phase. Additive message type (same rule as `revoke`).
    #[serde(rename = "cancel")]
    Cancel { v: u8 },
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(tag = "type", rename_all_fields = "camelCase")]
pub enum Outbound {
    #[serde(rename = "offer")]
    Offer { v: u8, nonce: String },
    #[serde(rename = "submit_result")]
    SubmitResult {
        v: u8,
        accepted: bool,
        attempts_remaining: u8,
        #[serde(skip_serializing_if = "Option::is_none")]
        reason: Option<String>,
    },
    #[serde(rename = "success")]
    Success { v: u8, device_id: String },
    #[serde(rename = "error")]
    Error { v: u8, reason: String },
    #[serde(rename = "resume_result")]
    ResumeResult {
        v: u8,
        accepted: bool,
        #[serde(skip_serializing_if = "Option::is_none")]
        reason: Option<String>,
        /// FR-05: identifies this Session's movement datagrams. Only set
        /// when accepted; see docs/protocol/pairing.md, Movement channel.
        #[serde(skip_serializing_if = "Option::is_none")]
        epoch: Option<u64>,
    },
    #[serde(rename = "heartbeat_result")]
    HeartbeatResult { v: u8 },
    /// FR-11: acknowledges a Phone-initiated `revoke`; the Paired Device is
    /// gone from this PC and its Session has ended.
    #[serde(rename = "revoke_result")]
    RevokeResult {
        v: u8,
        #[serde(skip_serializing_if = "Option::is_none")]
        reason: Option<String>,
    },
}

fn error(reason: impl Into<String>) -> Vec<Outbound> {
    vec![Outbound::Error {
        v: PROTOCOL_VERSION,
        reason: reason.into(),
    }]
}

/// Sanity bounds for FR-07 text edits: a Paired Device is trusted, but a
/// corrupt or hostile payload must not turn into an unbounded injection
/// loop on the PC.
pub const MAX_TEXT_DELETE_BEFORE: u32 = 100_000;
pub const MAX_TEXT_BYTES: usize = 1024 * 1024;

/// `input` payloads on the control channel: newline-free JSON tagged by
/// `kind`. Clicks are FR-05; text is FR-07; key codes (FR-08 special keys,
/// FR-09 modifiers and letters) reuse the same `kind:"key"` shape.
#[derive(Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(tag = "kind", rename_all_fields = "camelCase")]
pub enum InputPayload {
    #[serde(rename = "mouse")]
    Mouse {
        #[serde(rename = "button")]
        button: MouseWireButton,
        down: bool,
    },
    /// FR-07: Unicode text to insert, after `delete_before` Backspace
    /// presses replaying the corresponding local deletion. Required on
    /// the wire (FR-07 is the first version carrying text at all).
    #[serde(rename = "text")]
    Text { text: String, delete_before: u32 },
    /// FR-08/FR-09: a key code — special key, modifier or ASCII letter —
    /// as a stable logical name, independent of the PC keyboard layout.
    /// Still held inside the Session until released.
    #[serde(rename = "key")]
    Key { key: KeyCodeWire, down: bool },
}

// Hand-written so a `{:?}` of a parsed payload can never print typed text
// (SPEC section 12), matching the redacting Debug for InputEvent::Text.
impl std::fmt::Debug for InputPayload {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            InputPayload::Mouse { button, down } => f
                .debug_struct("Mouse")
                .field("button", button)
                .field("down", down)
                .finish(),
            InputPayload::Text { delete_before, .. } => f
                .debug_struct("Text")
                .field("text", &"<redacted>")
                .field("delete_before", delete_before)
                .finish(),
            InputPayload::Key { key, down } => f
                .debug_struct("Key")
                .field("key", key)
                .field("down", down)
                .finish(),
        }
    }
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum MouseWireButton {
    Left,
    Right,
}

/// FR-08 special-key codes on the wire (docs/protocol/pairing.md): stable
/// names, independent of any host layout or platform keycode numbering.
#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
pub enum SpecialKeyWire {
    #[serde(rename = "escape")]
    Escape,
    #[serde(rename = "tab")]
    Tab,
    #[serde(rename = "enter")]
    Enter,
    #[serde(rename = "backspace")]
    Backspace,
    #[serde(rename = "delete")]
    Delete,
    #[serde(rename = "home")]
    Home,
    #[serde(rename = "end")]
    End,
    #[serde(rename = "pageUp")]
    PageUp,
    #[serde(rename = "pageDown")]
    PageDown,
    #[serde(rename = "arrowUp")]
    ArrowUp,
    #[serde(rename = "arrowDown")]
    ArrowDown,
    #[serde(rename = "arrowLeft")]
    ArrowLeft,
    #[serde(rename = "arrowRight")]
    ArrowRight,
}

impl SpecialKeyWire {
    /// The stable wire name of a FR-08 key (docs/protocol/pairing.md).
    pub fn wire_name(&self) -> &'static str {
        match self {
            SpecialKeyWire::Escape => "escape",
            SpecialKeyWire::Tab => "tab",
            SpecialKeyWire::Enter => "enter",
            SpecialKeyWire::Backspace => "backspace",
            SpecialKeyWire::Delete => "delete",
            SpecialKeyWire::Home => "home",
            SpecialKeyWire::End => "end",
            SpecialKeyWire::PageUp => "pageUp",
            SpecialKeyWire::PageDown => "pageDown",
            SpecialKeyWire::ArrowUp => "arrowUp",
            SpecialKeyWire::ArrowDown => "arrowDown",
            SpecialKeyWire::ArrowLeft => "arrowLeft",
            SpecialKeyWire::ArrowRight => "arrowRight",
        }
    }

    /// The FR-08 key a wire name refers to, if any (F1-F12 are 1.1).
    pub fn from_wire_name(name: &str) -> Option<Self> {
        Some(match name {
            "escape" => Self::Escape,
            "tab" => Self::Tab,
            "enter" => Self::Enter,
            "backspace" => Self::Backspace,
            "delete" => Self::Delete,
            "home" => Self::Home,
            "end" => Self::End,
            "pageUp" => Self::PageUp,
            "pageDown" => Self::PageDown,
            "arrowUp" => Self::ArrowUp,
            "arrowDown" => Self::ArrowDown,
            "arrowLeft" => Self::ArrowLeft,
            "arrowRight" => Self::ArrowRight,
            _ => return None,
        })
    }
}

/// FR-09 modifier keys on the wire (docs/protocol/pairing.md): stable names,
/// independent of any host layout or platform keycode numbering, exactly
/// like [`SpecialKeyWire`].
#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
pub enum ModifierWire {
    #[serde(rename = "ctrl")]
    Ctrl,
    #[serde(rename = "alt")]
    Alt,
    #[serde(rename = "shift")]
    Shift,
    #[serde(rename = "win")]
    Win,
}

impl ModifierWire {
    /// The stable wire name of a FR-09 modifier.
    pub fn wire_name(&self) -> &'static str {
        match self {
            ModifierWire::Ctrl => "ctrl",
            ModifierWire::Alt => "alt",
            ModifierWire::Shift => "shift",
            ModifierWire::Win => "win",
        }
    }

    /// The FR-09 modifier a wire name refers to, if any.
    pub fn from_wire_name(name: &str) -> Option<Self> {
        Some(match name {
            "ctrl" => Self::Ctrl,
            "alt" => Self::Alt,
            "shift" => Self::Shift,
            "win" => Self::Win,
            _ => return None,
        })
    }
}

impl From<ModifierWire> for Modifier {
    fn from(modifier: ModifierWire) -> Self {
        match modifier {
            ModifierWire::Ctrl => Modifier::Ctrl,
            ModifierWire::Alt => Modifier::Alt,
            ModifierWire::Shift => Modifier::Shift,
            ModifierWire::Win => Modifier::Win,
        }
    }
}

/// One logical key code on the wire: a FR-08 special key, a FR-09 modifier,
/// or a FR-09 ASCII letter (`a`-`z`). All travel the same `kind:"key"`
/// payload as stable names — never characters, never host keycodes — so
/// the PC keyboard layout cannot alter them (SPEC section 5). Letters ride
/// as their own single-character names and nothing else does: `escape` and
/// friends are longer, `ctrl`/`alt`/`shift`/`win` are reserved above.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum KeyCodeWire {
    Special(SpecialKeyWire),
    Modifier(ModifierWire),
    Letter(Letter),
}

impl KeyCodeWire {
    /// The wire name of any key code (docs/protocol/pairing.md).
    pub fn wire_name(&self) -> String {
        match self {
            KeyCodeWire::Special(key) => key.wire_name().into(),
            KeyCodeWire::Modifier(modifier) => modifier.wire_name().into(),
            // The name of a letter key is the lowercase letter itself.
            KeyCodeWire::Letter(letter) => letter.as_char().to_string(),
        }
    }

    /// The key code a wire name refers to, if any. Anything else — `f1`
    /// (1.1, FR-13), uppercase letters, multi-character strings — is
    /// `None` and rejected as `bad-input` by the caller.
    pub fn from_wire_name(name: &str) -> Option<Self> {
        if let Some(key) = SpecialKeyWire::from_wire_name(name) {
            return Some(KeyCodeWire::Special(key));
        }
        if let Some(modifier) = ModifierWire::from_wire_name(name) {
            return Some(KeyCodeWire::Modifier(modifier));
        }
        let mut chars = name.chars();
        match (chars.next(), chars.next()) {
            // Exactly one ASCII lowercase letter: a letter key.
            (Some(c), None) => Letter::from_char(c).map(KeyCodeWire::Letter),
            _ => None,
        }
    }
}

impl Serialize for KeyCodeWire {
    fn serialize<S: serde::Serializer>(&self, serializer: S) -> Result<S::Ok, S::Error> {
        serializer.serialize_str(&self.wire_name())
    }
}

impl<'de> Deserialize<'de> for KeyCodeWire {
    fn deserialize<D: serde::Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        struct KeyCodeVisitor;

        impl serde::de::Visitor<'_> for KeyCodeVisitor {
            type Value = KeyCodeWire;

            fn expecting(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
                formatter.write_str("a key code name (docs/protocol/pairing.md)")
            }

            fn visit_str<E: serde::de::Error>(self, name: &str) -> Result<Self::Value, E> {
                KeyCodeWire::from_wire_name(name)
                    .ok_or_else(|| E::custom(format!("unknown key code: {name:?}")))
            }
        }

        deserializer.deserialize_str(KeyCodeVisitor)
    }
}

impl From<SpecialKeyWire> for SpecialKey {
    fn from(key: SpecialKeyWire) -> Self {
        match key {
            SpecialKeyWire::Escape => SpecialKey::Escape,
            SpecialKeyWire::Tab => SpecialKey::Tab,
            SpecialKeyWire::Enter => SpecialKey::Enter,
            SpecialKeyWire::Backspace => SpecialKey::Backspace,
            SpecialKeyWire::Delete => SpecialKey::Delete,
            SpecialKeyWire::Home => SpecialKey::Home,
            SpecialKeyWire::End => SpecialKey::End,
            SpecialKeyWire::PageUp => SpecialKey::PageUp,
            SpecialKeyWire::PageDown => SpecialKey::PageDown,
            SpecialKeyWire::ArrowUp => SpecialKey::ArrowUp,
            SpecialKeyWire::ArrowDown => SpecialKey::ArrowDown,
            SpecialKeyWire::ArrowLeft => SpecialKey::ArrowLeft,
            SpecialKeyWire::ArrowRight => SpecialKey::ArrowRight,
        }
    }
}

impl From<MouseWireButton> for MouseButton {
    fn from(button: MouseWireButton) -> Self {
        match button {
            MouseWireButton::Left => MouseButton::Left,
            MouseWireButton::Right => MouseButton::Right,
        }
    }
}

/// The dialog data the PC shows once it knows the Phone's certificate.
#[derive(Debug, Clone)]
pub struct PairingDialog {
    pub display_name: String,
    pub value: String,
    pub nonce: [u8; 16],
    pub pc_fp: [u8; 32],
}

/// Issue #25 (D3): which phase of the live Pairing Attempt the pairing
/// page shows. Derived fresh from the attempt + view on every read, so
/// the page can never disagree with the handshake about the state.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PairingPhase {
    /// No attempt is open (never opened, completed, or cancelled).
    NoAttempt,
    /// An attempt is open but no Phone has said hello yet: D3 shows
    /// waiting-for-Phone with the PC IP:port.
    WaitingForPhone,
    /// Hello seen: D3 shows the Phone Display Name, the six-digit value,
    /// the QR and the countdown; the submission is still outstanding.
    AwaitingSubmission,
    /// The verified submission awaits the one PC confirmation: D3 shows
    /// "awaiting" and the tray/GNOME Confirm action is enabled.
    AwaitingConfirmation,
    /// The PC has confirmed; the Phone is finishing. D3 shows "done".
    Confirmed,
    /// The attempt expired (the page stays open with **New code**).
    Expired,
}

/// The D3 page's read model for one Pairing Attempt (issue #25).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PairingView {
    pub phase: PairingPhase,
    /// The Phone's Display Name from `hello` (untrusted text; escaped by
    /// the page). `None` before hello.
    pub display_name: Option<String>,
    /// The six-digit Verification Value once hello binds it to this
    /// Phone's certificate. `None` before hello.
    pub value: Option<String>,
    /// Milliseconds until the attempt expires (the hello-anchored 120 s
    /// clock from #23), saturation-clamped at 0. `None` with no attempt.
    pub expires_in_ms: Option<u128>,
    /// The raw nonce the D3 QR needs (same value as the dialog).
    /// `None` before hello.
    pub nonce: Option<[u8; 16]>,
}

impl std::fmt::Debug for Shared {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Shared")
            .field("pc_fp", &self.pc_fp)
            .finish_non_exhaustive()
    }
}

/// Process-local pairing state shared by the tray actions and every connection.
pub struct Shared {
    pub attempt: Mutex<Option<PairingAttempt>>,
    /// Durable authorizations, keyed by Device Identity. A Display Name never
    /// replaces an entry; a reinstalled Phone gets a second entry.
    pub paired: Mutex<Vec<PairedDevice>>,
    /// The one live Session, if any (ADR-0004). A new Session preempts it.
    pub session: Mutex<SingleSession>,
    data_dir: std::path::PathBuf,
    /// Issue #25 (D3): the pairing page's view of the live attempt — the
    /// Phone's Display Name/value/nonce from `hello`, so the page can
    /// render the QR and countdown without the attempt type holding
    /// Phone-supplied data. Cleared when the attempt opens or is
    /// cancelled; the phase/countdown always come fresh from the
    /// attempt itself (see [`Shared::pairing_state`]). (The old
    /// `dialog_shown` flag is gone: the confirmation gate is the
    /// verified submission, issue #25/Q10, not presentation.)
    pub pairing_view: Mutex<Option<PairingDialog>>,
    pub pc_fp: [u8; 32],
    pub on_offer: Mutex<Vec<Box<dyn Fn(PairingDialog) + Send + Sync>>>,
    pub on_paired: Mutex<Vec<Box<dyn Fn(PairedDevice) + Send + Sync>>>,
    /// Issue #25 (Q32): invoked by the loopback status page's Pause/Resume
    /// control so it stops/starts the real servers exactly like the tray
    /// toggle (registered in `main` with the `Servers` handle). With no
    /// hook registered (tests), [`Shared::toggle_pause`] just flips the
    /// paused flag.
    pub on_pause_toggle: Mutex<Vec<Box<dyn Fn(bool) + Send + Sync>>>,
    pub injector_calls: Mutex<usize>,
    /// The platform injection seam (FR-05). Registered once at startup;
    /// tests install a [`crate::injector::RecordingInjector`].
    pub injector: Mutex<Option<Arc<dyn InputInjector>>>,
    /// FR-12: the registered injector's live tray error (e.g. denied/revoked
    /// Wayland consent), mirrored at registration so the tray snapshot can
    /// read it without depending on the Linux injector type.
    pub injector_error_msg: Mutex<Option<String>>,
    /// FR-10 Pause: while true the agent stops listening and accepting
    /// input (the tray also withdraws the advertisement and stops the
    /// servers). Paired Devices are kept.
    paused: AtomicBool,
}

impl Shared {
    pub fn new(pc_fp: [u8; 32], data_dir: std::path::PathBuf) -> Self {
        let paired = load_paired(&data_dir);
        Self {
            attempt: Mutex::new(None),
            paired: Mutex::new(paired),
            session: Mutex::new(SingleSession::default()),
            data_dir,
            pairing_view: Mutex::new(None),
            pc_fp,
            on_offer: Mutex::new(Vec::new()),
            on_paired: Mutex::new(Vec::new()),
            on_pause_toggle: Mutex::new(Vec::new()),
            injector_calls: Mutex::new(0),
            injector: Mutex::new(None),
            injector_error_msg: Mutex::new(None),
            paused: AtomicBool::new(false),
        }
    }

    /// FR-10 Pause: stop accepting new handshakes and input. The tray stops
    /// the servers too, so this is defence in depth for connections already
    /// in flight. Paired Devices are kept.
    pub fn set_paused(&self, paused: bool) {
        self.paused.store(paused, Ordering::Relaxed);
        if paused {
            // FR-10/§8: pausing ends the live Session, releasing every held
            // key and mouse button, exactly like a connection loss. A later
            // Resume therefore starts from no held state; the Phone must
            // open a fresh Session (resume) to send input again.
            let released = self.session.lock().unwrap().end_any();
            self.release_held(released);
        }
    }

    pub fn is_paused(&self) -> bool {
        self.paused.load(Ordering::Relaxed)
    }

    /// Issue #25 (Q32): flip Pause/Resume for the loopback status page.
    /// Routes through the registered hook when `main` installed one (it
    /// stops/starts the real servers like the tray does); otherwise just
    /// flips the flag the protocol layer already gates on.
    pub fn toggle_pause(&self) {
        let target = !self.is_paused();
        let hooks = self.on_pause_toggle.lock().unwrap();
        if hooks.is_empty() {
            drop(hooks);
            self.set_paused(target);
            return;
        }
        for hook in hooks.iter() {
            hook(target);
        }
    }

    /// Issue #25 (Q33): end the live Pairing Attempt for good — the code
    /// is unusable afterwards and any pending confirmation cannot succeed.
    /// Used by the Phone `cancel` message and the D3 Cancel button/beacon.
    pub fn cancel_attempt(&self) {
        *self.attempt.lock().unwrap() = None;
        *self.pairing_view.lock().unwrap() = None;
    }

    /// Issue #25 (Q10): true while a locally-verified Phone submission
    /// awaits the one PC confirmation — the single gate shared by the
    /// tray item, the GNOME status page, and the D3 confirmation state.
    /// Expired attempts never count, so the gate re-disables on expiry.
    pub fn awaiting_confirmation(&self, now_ms: u128) -> bool {
        self.attempt
            .lock()
            .unwrap()
            .as_ref()
            .is_some_and(|attempt| attempt.awaiting_confirmation() && !attempt.is_expired(now_ms))
    }

    /// One consistent snapshot for the tray status derivation (FR-10).
    /// Lock order is attempt → session → paired, everywhere.
    pub fn tray_snapshot(&self, now_ms: u128) -> crate::tray::TraySnapshot {
        let pairing_open = self
            .attempt
            .lock()
            .unwrap()
            .as_ref()
            .is_some_and(|attempt| attempt.is_open() && !attempt.is_expired(now_ms));
        let active_device_id = self
            .session
            .lock()
            .unwrap()
            .active()
            .map(|active| active.device_id);
        let paired = self.paired.lock().unwrap().clone();
        crate::tray::TraySnapshot {
            paused: self.is_paused(),
            pairing_open,
            active_device_id,
            paired,
            injector_error: self.injector_error(),
            awaiting_confirmation: self.awaiting_confirmation(now_ms),
        }
    }

    /// FR-12: the registered injector's current tray error, if any. The
    /// injector slot itself is the live source (the EIS worker updates its
    /// own state on consent loss). Cheap and lock-order-safe: the injector
    /// lock is taken only here and in `inject`, never nested inside
    /// another lock.
    /// The agent data dir (identity + paired devices live here too).
    /// Issue #25 (Q32): the loopback admin server publishes its URL here
    /// for the GNOME launcher.
    pub fn admin_url_dir(&self) -> std::path::PathBuf {
        self.data_dir.clone()
    }

    pub fn injector_error(&self) -> Option<String> {
        let guard = self.injector.lock().unwrap();
        guard.as_ref().and_then(|injector| injector.status_error())
    }

    /// Issue #25 (D1.4): the registered injector's backend name for the
    /// Setup-help status line, or the generic label before registration.
    pub fn injector_backend_label(&self) -> &'static str {
        let guard = self.injector.lock().unwrap();
        guard
            .as_ref()
            .map(|injector| injector.backend_label())
            .unwrap_or("the platform input injector")
    }

    /// Called by the tray's explicit "Show pairing code" action only.
    pub fn open_attempt(&self, now_ms: u128, nonce: [u8; 16]) -> PairingAttempt {
        let attempt = PairingAttempt::open(now_ms, nonce);
        *self.pairing_view.lock().unwrap() = None;
        *self.attempt.lock().unwrap() = Some(attempt.clone());
        attempt
    }

    /// Issue #25 (D3): the pairing page's read model for the live attempt.
    /// Phase and countdown are derived fresh from the attempt (never
    /// stored), so the page cannot disagree with the handshake; the
    /// Display Name/value/QR inputs come from the hello-time view slot.
    /// An expired attempt lingers as [`PairingPhase::Expired`] so D3 can
    /// offer **New code** instead of vanishing.
    pub fn pairing_state(&self, now_ms: u128) -> PairingView {
        let attempt = self.attempt.lock().unwrap();
        let Some(attempt) = attempt.as_ref() else {
            return PairingView {
                phase: PairingPhase::NoAttempt,
                display_name: None,
                value: None,
                expires_in_ms: None,
                nonce: None,
            };
        };
        let dialog = self.pairing_view.lock().unwrap().clone();
        let expires_in_ms = Some(attempt.expires_at_ms().saturating_sub(now_ms));
        if attempt.is_expired(now_ms) {
            return PairingView {
                phase: PairingPhase::Expired,
                display_name: dialog.as_ref().map(|v| v.display_name.clone()),
                value: dialog.as_ref().map(|v| v.value.clone()),
                expires_in_ms,
                nonce: dialog.as_ref().map(|v| v.nonce),
            };
        }
        let phase = if attempt.is_pc_confirmed() {
            PairingPhase::Confirmed
        } else if !attempt.hello_seen() {
            PairingPhase::WaitingForPhone
        } else if attempt.awaiting_confirmation() {
            PairingPhase::AwaitingConfirmation
        } else {
            PairingPhase::AwaitingSubmission
        };
        PairingView {
            phase,
            display_name: dialog.as_ref().map(|v| v.display_name.clone()),
            value: dialog.as_ref().map(|v| v.value.clone()),
            expires_in_ms,
            nonce: dialog.as_ref().map(|v| v.nonce),
        }
    }

    /// Called by the tray's single explicit "Confirm pairing" action.
    /// Issue #25 (Q10): gated on the verified submission awaiting it (see
    /// [`PairingAttempt::pc_confirm`]), not on the dialog having been
    /// shown — the dialog is presentation; the submission is the fact.
    pub fn pc_confirm(&self, now_ms: u128) -> bool {
        match self.attempt.lock().unwrap().as_mut() {
            Some(attempt) => attempt.pc_confirm(now_ms),
            None => false,
        }
    }

    pub fn has_paired_device(&self) -> bool {
        !self.paired.lock().unwrap().is_empty()
    }

    /// True while a connection authenticated as `device_id` is a Paired
    /// Device, whatever else is running.
    pub fn is_paired(&self, device_id: &[u8; 32]) -> bool {
        self.paired
            .lock()
            .unwrap()
            .iter()
            .any(|device| &device.device_id == device_id)
    }

    /// FR-04: open the Session for a Paired Device. Any running Session is
    /// preempted and its held input released (ADR-0004). Returns the fresh
    /// token; only the connection that opened it can end the Session.
    pub fn session_open(&self, device_id: [u8; 32]) -> SessionToken {
        // FR-05: a fresh random epoch per Session identifies its movement
        // datagrams and resets the sequence acceptance window.
        let epoch = movement::random_epoch();
        let (token, released) = self.session.lock().unwrap().open(device_id, epoch);
        self.release_held(released);
        token
    }

    /// Issue #24: the device whose Session this connection's token lost to,
    /// if another device's Session now runs (ADR-0004 preemption). The
    /// serving loop pushes `preempted` on it proactively so the preempted
    /// Phone learns why before its next heartbeat — no probe resume, no
    /// steal-back. A superseded connection of the SAME device is not a
    /// preemption by another device: its next heartbeat gets `preempted`
    /// (harmless, defunct instance) but no push is owed.
    pub fn session_preempted_by_other(&self, token: SessionToken, device_id: &[u8; 32]) -> bool {
        let session = self.session.lock().unwrap();
        match session.active() {
            Some(active) => active.token != token && &active.device_id != device_id,
            None => false,
        }
    }

    /// End the Session opened with `token`, if it still runs; a preempted
    /// connection ends nothing. The released held inputs are injected as
    /// button releases (SPEC section 8: released on loss, not only goodbye).
    pub fn session_end(&self, token: SessionToken) -> Vec<u32> {
        let released = self.session.lock().unwrap().end(token);
        self.release_held(released.clone());
        if !released.is_empty() {
            eprintln!("Session ended; released {} held input(s)", released.len());
        }
        released
    }

    pub fn session_is_active(&self, token: SessionToken) -> bool {
        self.session.lock().unwrap().is_open(token)
    }

    /// True while a Pairing Attempt is live (or a Paired Device already exists).
    /// A socket read timeout must never end a live pairing session: the user
    /// needs human time to read the dialog and enter/scan the value.
    pub fn pairing_window_open(&self, now_ms: u128) -> bool {
        let attempt_open = self
            .attempt
            .lock()
            .unwrap()
            .as_ref()
            .is_some_and(|attempt| attempt.is_open() && !attempt.is_expired(now_ms));
        attempt_open || self.has_paired_device()
    }

    /// FR-11: revoke every Paired Device and drop any Session. (Used by the
    /// tray's "Revoke paired devices".)
    pub fn revoke(&self) {
        // Revocation removes every Paired Device and drops its Sessions; the
        // same Phone may pair again later with a fresh attempt (FR-11).
        let released = self.session.lock().unwrap().end_any();
        self.release_held(released);
        *self.paired.lock().unwrap() = Vec::new();
        save_paired(&self.data_dir, &[]);
    }

    /// FR-11: revoke the single Paired Device bound to `device_id` and end
    /// every Session of that Phone immediately. Identity is the key — a
    /// stale entry that merely shares a Display Name is a different device
    /// and is unaffected, and the live Session of another Paired Device
    /// keeps running. The same Phone may pair again later with a fresh
    /// code; revocation is not a permanent ban. Returns whether an entry
    /// was removed.
    pub fn revoke_device(&self, device_id: &[u8; 32]) -> bool {
        let mut paired = self.paired.lock().unwrap();
        let before = paired.len();
        paired.retain(|device| &device.device_id != device_id);
        let removed = paired.len() != before;
        if removed {
            save_paired(&self.data_dir, &paired);
        }
        drop(paired);
        if !removed {
            return false;
        }
        let released = self.session.lock().unwrap().end_for_device(device_id);
        self.release_held(released);
        true
    }

    /// FR-11: rename the Paired Device bound to `device_id` on this PC
    /// only. The Display Name is cosmetic and independently renameable on
    /// each side; it never selects or replaces an entry. Returns the
    /// renamed entry, or `None` when no such Paired Device exists.
    pub fn rename_device(&self, device_id: &[u8; 32], display_name: &str) -> Option<PairedDevice> {
        let mut paired = self.paired.lock().unwrap();
        let device = paired
            .iter_mut()
            .find(|device| &device.device_id == device_id)?;
        device.display_name = display_name.to_owned();
        let renamed = device.clone();
        save_paired(&self.data_dir, &paired);
        Some(renamed)
    }

    pub fn remember(&self, device: PairedDevice) {
        let mut paired = self.paired.lock().unwrap();
        paired.retain(|existing| existing.device_id != device.device_id);
        paired.push(device);
        save_paired(&self.data_dir, &paired);
    }

    /// Issue #25 (Q29/D2): the tray's "Request input permission again"
    /// action — re-request portal consent in-process (no agent restart).
    /// Delegates to the registered injector; a no-op without one.
    pub fn request_input_permission_again(&self) {
        if let Some(injector) = self.injector.lock().unwrap().as_ref() {
            injector.request_permission_again();
        } else {
            eprintln!("input permission re-requested, but no injector is registered");
        }
    }

    /// Forward one accepted event to the platform injector, if registered.
    pub fn inject(&self, event: InputEvent) {
        if let Some(injector) = self.injector.lock().unwrap().as_ref() {
            injector.inject(event);
        }
    }

    /// Held-input ids released by a Session ending (drop, preemption,
    /// revocation) become mouse button and key releases through the
    /// injector, so nothing is still held down after the Session is
    /// gone (SPEC section 8). Buttons, special keys, modifiers and
    /// letters are disjoint id namespaces.
    pub fn release_held(&self, released: Vec<u32>) {
        for id in released {
            if let Some(button) = MouseButton::from_id(id) {
                self.inject(InputEvent::Button {
                    button,
                    down: false,
                });
            } else if let Some(key) = SpecialKey::from_id(id) {
                self.inject(InputEvent::Key { key, down: false });
            } else if let Some(modifier) = Modifier::from_id(id) {
                self.inject(InputEvent::Modifier {
                    modifier,
                    down: false,
                });
            } else if let Some(letter) = Letter::from_id(id) {
                self.inject(InputEvent::Letter {
                    letter,
                    down: false,
                });
            }
        }
    }

    /// FR-05: accept one movement datagram against the pairing, the live
    /// Session and the sequence window. Returns the accepted packet, or
    /// `None` when the datagram is unpaired, stale, replayed, out-of-order
    /// or corrupt — never queued, never replayed.
    pub fn accept_movement(&self, datagram: &[u8]) -> Option<movement::Packet> {
        // FR-10 Pause: movement is input too and stops while paused.
        if self.is_paused() {
            return None;
        }
        // The key that decrypts the datagram identifies the Paired Device;
        // an unpaired sender fails against every stored key right here.
        let (device_id, packet) = {
            let paired = self.paired.lock().unwrap();
            let (device, packet) = movement::identify_sender(&paired, datagram)?;
            (device.device_id, packet)
        };
        {
            let mut session = self.session.lock().unwrap();
            // Only the live Session of this same Paired Device may move the
            // cursor, in this Session's epoch, with a strictly newer seq.
            if !session
                .active_mut()
                .is_some_and(|active| active.accept_movement(&device_id, packet.epoch, packet.seq))
            {
                return None;
            }
        }
        for event in movement::packet_events(packet) {
            self.inject(event);
        }
        Some(packet)
    }
}

fn paired_file(dir: &std::path::Path) -> std::path::PathBuf {
    dir.join("paired.json")
}

fn load_paired(dir: &std::path::Path) -> Vec<PairedDevice> {
    std::fs::read_to_string(paired_file(dir))
        .ok()
        .and_then(|text| serde_json::from_str(&text).ok())
        .unwrap_or_default()
}

fn save_paired(dir: &std::path::Path, devices: &[PairedDevice]) {
    let _ = std::fs::create_dir_all(dir);
    if let Ok(text) = serde_json::to_string_pretty(devices) {
        let _ = std::fs::write(paired_file(dir), text);
    }
}

/// Per-connection state derived from the TLS peer certificate and `hello`.
#[derive(Debug, Default)]
pub struct ConnectionState {
    pub phone_cert_der: Option<Vec<u8>>,
    pub phone_fp: Option<[u8; 32]>,
    pub display_name: String,
    pub expected: Option<String>,
    pub value_accepted: bool,
    /// The Session opened by this connection, if it resumed (FR-04).
    pub token: Option<SessionToken>,
}

/// Peer fingerprint from the certificate the TLS verifier captured, falling
/// back to the one observed during `hello` on the same connection.
fn phone_fingerprint(session: &ConnectionState) -> Option<[u8; 32]> {
    if let Some(fp) = session.phone_fp {
        return Some(fp);
    }
    session
        .phone_cert_der
        .as_ref()
        .filter(|der| !der.is_empty())
        .map(|der| fingerprint(der))
}

/// The pure message seam. `now_ms` is injected so expiry is deterministic.
pub fn handle_message(
    shared: &Shared,
    session: &mut ConnectionState,
    now_ms: u128,
    line: &str,
) -> Vec<Outbound> {
    let message: Inbound = match serde_json::from_str(line) {
        Ok(message) => message,
        Err(_) => return error("bad-message"),
    };
    if match &message {
        Inbound::Hello { v, .. }
        | Inbound::Submit { v, .. }
        | Inbound::Confirm { v }
        | Inbound::Input { v, .. }
        | Inbound::Resume { v }
        | Inbound::Heartbeat { v }
        | Inbound::Revoke { v }
        | Inbound::Cancel { v } => *v != PROTOCOL_VERSION,
    } {
        return error("unsupported-version");
    }

    match message {
        Inbound::Hello { display_name, .. } => {
            // FR-10 Pause: a paired Phone that connects new while paused is
            // rejected, exactly like an unpaired one without an open attempt.
            if shared.is_paused() {
                let _ = display_name;
                return error("paused");
            }
            let attempt_open = shared
                .attempt
                .lock()
                .unwrap()
                .as_ref()
                .is_some_and(|attempt| attempt.is_open() && !attempt.is_expired(now_ms));
            if channel_gate(
                MessageKind::Pairing,
                shared.has_paired_device(),
                attempt_open,
            ) != ChannelGate::Pairing
            {
                return error("no-open-attempt");
            }
            // Trust only the certificate observed in the TLS handshake; the
            // JSON `phoneCert` is informational and must never drive the SAS.
            let cert_der = match session.phone_cert_der.clone() {
                Some(der) if !der.is_empty() => der,
                _ => return error("bad-phone-certificate"),
            };
            let phone_fp = fingerprint(&cert_der);
            let (expected, nonce) = {
                let mut attempt_guard = shared.attempt.lock().unwrap();
                let Some(attempt) = attempt_guard.as_mut() else {
                    return error("no-open-attempt");
                };
                // Issue #23 (Q10): the 120 s clock starts at Phone hello,
                // so the agent expiry matches the Phone countdown. The
                // pre-hello expiry above still rejects a hello that arrives
                // after it (AC6); a second hello never extends the attempt.
                attempt.note_hello(now_ms);
                (attempt.value(&shared.pc_fp, &phone_fp), attempt.nonce())
            };
            let dialog = PairingDialog {
                display_name: display_name.clone(),
                value: expected.clone(),
                nonce,
                pc_fp: shared.pc_fp,
            };
            for callback in shared.on_offer.lock().unwrap().iter() {
                callback(dialog.clone());
            }
            *shared.pairing_view.lock().unwrap() = Some(dialog);
            session.phone_cert_der = Some(cert_der);
            session.phone_fp = Some(phone_fp);
            session.display_name = display_name;
            session.expected = Some(expected);
            vec![Outbound::Offer {
                v: PROTOCOL_VERSION,
                nonce: base64::engine::general_purpose::STANDARD.encode(nonce),
            }]
        }
        Inbound::Submit { value, .. } => {
            // FR-10 Pause: a Pairing Attempt can be in flight on a pre-pause
            // connection; no value is accepted or counted while paused.
            if shared.is_paused() {
                return error("paused");
            }
            if session.phone_fp.is_none() || session.expected.is_none() {
                return error("hello-required");
            }
            let mut attempt_guard = shared.attempt.lock().unwrap();
            let Some(attempt) = attempt_guard.as_mut() else {
                return error("no-open-attempt");
            };
            let expected = session.expected.clone().unwrap();
            let outcome = attempt.submit(now_ms, &expected, &value);
            match outcome {
                SubmitOutcome::Accepted => {
                    session.value_accepted = true;
                    vec![Outbound::SubmitResult {
                        v: PROTOCOL_VERSION,
                        accepted: true,
                        attempts_remaining: attempt.attempts_remaining(),
                        reason: None,
                    }]
                }
                SubmitOutcome::Wrong { attempts_remaining } => vec![Outbound::SubmitResult {
                    v: PROTOCOL_VERSION,
                    accepted: false,
                    attempts_remaining,
                    reason: Some("wrong-value".into()),
                }],
                // Issue #25: the attempt is *not* discarded on expiry/
                // exhaustion — D3 must keep showing its terminal phase
                // (Expired + New code) instead of flipping to waiting.
                // A closed/expired attempt admits nothing further (submit
                // above re-checks), and the next `open_attempt` replaces it.
                SubmitOutcome::Expired => error("attempt-expired"),
                SubmitOutcome::Exhausted => error("too-many-attempts"),
            }
        }
        Inbound::Confirm { .. } => {
            // FR-10 Pause: pairing cannot complete while paused, even on a
            // connection opened before the pause.
            if shared.is_paused() {
                return error("paused");
            }
            let mut attempt_guard = shared.attempt.lock().unwrap();
            let Some(attempt) = attempt_guard.as_ref() else {
                return error("no-open-attempt");
            };
            if attempt.is_expired(now_ms) || !attempt.is_open() {
                // Keep the attempt for D3's Expired phase (#25); it
                // admits no further confirmations.
                return error("attempt-expired");
            }
            if !session.value_accepted {
                return error("submit-required");
            }
            if !attempt.is_pc_confirmed() {
                return error("awaiting-pc-confirm");
            }
            let (phone_fp, pc_fp) = match (session.phone_fp, shared.pc_fp) {
                (Some(phone), pc) => (phone, pc),
                _ => return error("hello-required"),
            };
            let nonce = attempt.nonce();
            let device = PairedDevice {
                device_id: phone_fp,
                display_name: session.display_name.clone(),
                pc_fp,
                movement_key: movement_key(&pc_fp, &phone_fp, &nonce, &phone_fp),
                created_at_ms: now_ms,
            };
            drop(attempt_guard);
            shared.remember(device.clone());
            for callback in shared.on_paired.lock().unwrap().iter() {
                callback(device.clone());
            }
            // Keep the closed attempt + view so D3 shows the terminal
            // "done" phase (issue #25) instead of waiting-for-Phone.
            shared.attempt.lock().unwrap().as_mut().map(|a| a.close());
            vec![Outbound::Success {
                v: PROTOCOL_VERSION,
                device_id: hex(&phone_fp),
            }]
        }
        Inbound::Resume { .. } => {
            // FR-10 Pause: no new Session while paused.
            if shared.is_paused() {
                return vec![Outbound::ResumeResult {
                    v: PROTOCOL_VERSION,
                    accepted: false,
                    reason: Some("paused".into()),
                    epoch: None,
                }];
            }
            // FR-04: a Paired Device opens a Session by resuming. No Pairing
            // Attempt is or must be open; the trust is the TLS peer
            // certificate, matched against a stored Paired Device.
            let phone_fp = match phone_fingerprint(session) {
                Some(fp) => fp,
                None => {
                    return vec![Outbound::ResumeResult {
                        v: PROTOCOL_VERSION,
                        accepted: false,
                        reason: Some("no-certificate".into()),
                        epoch: None,
                    }]
                }
            };
            if !shared.is_paired(&phone_fp) {
                return vec![Outbound::ResumeResult {
                    v: PROTOCOL_VERSION,
                    accepted: false,
                    reason: Some("not-paired".into()),
                    epoch: None,
                }];
            }
            let token = shared.session_open(phone_fp);
            // FR-05: the epoch minted for this Session rides along so the
            // Phone can stamp its movement datagrams (docs/protocol/pairing.md).
            let epoch = shared
                .session
                .lock()
                .unwrap()
                .active()
                .expect("session_open just opened a Session")
                .movement_epoch();
            session.token = Some(token);
            vec![Outbound::ResumeResult {
                v: PROTOCOL_VERSION,
                accepted: true,
                reason: None,
                epoch: Some(epoch),
            }]
        }
        Inbound::Heartbeat { .. } => {
            // FR-10 Pause: pausing already ended the Session (set_paused);
            // a heartbeat must not keep it alive or appear accepted.
            if shared.is_paused() {
                return error("paused");
            }
            // Liveness only: a heartbeat routes no input and needs the open
            // Session of this same connection.
            match session.token.filter(|t| shared.session_is_active(*t)) {
                Some(_) => vec![Outbound::HeartbeatResult {
                    v: PROTOCOL_VERSION,
                }],
                // Issue #24: distinguish the two deaths a live Session
                // cannot tell apart from the socket alone. The heartbeat
                // must never be answered by reopening a Session (a probe
                // `resume` here would steal it back from the other Phone).
                // Still paired but the Session is gone → another Paired
                // Device preempted this one (ADR-0004). No longer paired →
                // this Phone was revoked on the PC (FR-11); the Phone
                // removes its entry, exactly like the offline `not-paired`
                // resume refusal. A connection that never opened a Session
                // keeps the generic reason.
                //
                // Session-gone is judged by the token, not by whether this
                // device still owns the active Session: the same Phone
                // reconnecting after a Wi-Fi drop supersedes its own stale
                // connection (ADR-0004) — that old connection is likewise
                // gone, still paired, `preempted`. Harmless: the old
                // instance is defunct; if it somehow resumed it would only
                // preempt itself.
                None => {
                    let paired = phone_fingerprint(session).is_some_and(|fp| shared.is_paired(&fp));
                    if session.token.is_none() {
                        error("no-session")
                    } else if paired {
                        error("preempted")
                    } else {
                        error("not-paired")
                    }
                }
            }
        }
        Inbound::Revoke { .. } => {
            // FR-11: the Phone revokes its own Paired Device on this PC.
            // Identity is the TLS peer certificate — a Phone can only revoke
            // itself, never another Paired Device. The effect mirrors a
            // PC-side revocation: entry deleted, Session ended, held input
            // released, and the Phone may pair again later with a fresh code.
            if shared.is_paused() {
                return vec![Outbound::RevokeResult {
                    v: PROTOCOL_VERSION,
                    reason: Some("paused".into()),
                }];
            }
            let phone_fp = match phone_fingerprint(session) {
                Some(fp) => fp,
                None => {
                    return vec![Outbound::RevokeResult {
                        v: PROTOCOL_VERSION,
                        reason: Some("no-certificate".into()),
                    }]
                }
            };
            if !shared.is_paired(&phone_fp) {
                return vec![Outbound::RevokeResult {
                    v: PROTOCOL_VERSION,
                    reason: Some("not-paired".into()),
                }];
            }
            shared.revoke_device(&phone_fp);
            // The revoking connection's Session is over; the drop guard must
            // not end another Session that reuses nothing (token is stale).
            session.token = None;
            vec![Outbound::RevokeResult {
                v: PROTOCOL_VERSION,
                reason: None,
            }]
        }
        Inbound::Cancel { .. } => {
            // Issue #23 (Q13, AC4): a Phone cancel aborts the Pairing
            // Attempt for good — the code is unusable afterwards even on a
            // fresh hello, and a pending tray confirmation cannot succeed.
            // Only the connection that said hello may cancel its attempt.
            if session.phone_fp.is_none() {
                return error("hello-required");
            }
            shared.cancel_attempt();
            vec![]
        }
        Inbound::Input { payload, .. } => {
            // FR-10 Pause: input stops while paused, even inside a live
            // Session whose socket has not dropped yet.
            if shared.is_paused() {
                return error("paused");
            }
            if !shared.has_paired_device() {
                return error("unpaired");
            }
            // Input only flows within the open Session of this connection —
            // a preempted or never-resumed connection is rejected.
            let token = match session.token.filter(|t| shared.session_is_active(*t)) {
                Some(token) => token,
                None => return error("no-session"),
            };
            // FR-05: clicks travel here as {"kind":"mouse",...} JSON payloads
            // on the reliable control channel; movement never does.
            let input: InputPayload = match serde_json::from_str(&payload) {
                Ok(input) => input,
                Err(_) => return error("bad-input"),
            };
            match input {
                InputPayload::Mouse { button, down } => {
                    let button: MouseButton = button.into();
                    // Held tracking belongs to the Session so a lost connection
                    // releases the button (SPEC section 12); the injector runs
                    // unconditionally — a release without a held press still releases.
                    hold_or_release(&shared, token, button.id(), down);
                    shared.inject(InputEvent::Button { button, down });
                    *shared.injector_calls.lock().unwrap() += 1;
                    vec![]
                }
                InputPayload::Text {
                    text,
                    delete_before,
                } => {
                    // FR-07: committed Unicode text. Never logged or stored;
                    // forwarded straight to the injector, inside the Session
                    // gate above, like every other input.
                    if delete_before > MAX_TEXT_DELETE_BEFORE || text.len() > MAX_TEXT_BYTES {
                        return error("bad-input");
                    }
                    if text.is_empty() && delete_before == 0 {
                        return vec![];
                    }
                    shared.inject(InputEvent::Text {
                        text,
                        delete_before,
                    });
                    *shared.injector_calls.lock().unwrap() += 1;
                    vec![]
                }
                InputPayload::Key { key, down } => {
                    // FR-08/FR-09: a key code. Held inside the Session like
                    // a button, so losing the connection releases it; the
                    // injector runs unconditionally — a release without a
                    // held press still releases (SPEC section 8).
                    // Combinations are emergent: the Phone presses the
                    // modifier first, so the OS key state already holds it
                    // when the partner key arrives.
                    let (event, id) = match key {
                        KeyCodeWire::Special(key) => {
                            let key: SpecialKey = key.into();
                            (InputEvent::Key { key, down }, key.id())
                        }
                        KeyCodeWire::Modifier(key) => {
                            let modifier: Modifier = key.into();
                            (InputEvent::Modifier { modifier, down }, modifier.id())
                        }
                        KeyCodeWire::Letter(letter) => {
                            (InputEvent::Letter { letter, down }, letter.id())
                        }
                    };
                    hold_or_release(&shared, token, id, down);
                    shared.inject(event);
                    *shared.injector_calls.lock().unwrap() += 1;
                    vec![]
                }
            }
        }
    }
}

/// Hold or release a mouse button or special key inside the Session opened
/// with `token`. The injector runs unconditionally in the caller — a
/// release without a held press still releases (SPEC section 8).
fn hold_or_release(shared: &Shared, token: SessionToken, id: u32, down: bool) {
    let _ = if down {
        shared.session.lock().unwrap().hold(token, id)
    } else {
        shared.session.lock().unwrap().release(token, id)
    };
}

fn hex(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        out.push(HEX[(byte >> 4) as usize] as char);
        out.push(HEX[(byte & 0x0f) as usize] as char);
    }
    out
}

/// Accept any self-signed client certificate; capture its DER so the Phone's
/// Device Identity can be bound during Pairing. PKI trust comes from the SAS,
/// not from a CA (ADR-0001).
#[derive(Debug)]
struct CapturingVerifier {
    peer: Arc<Mutex<Option<Vec<u8>>>>,
    shared: Arc<Shared>,
}

impl ClientCertVerifier for CapturingVerifier {
    fn root_hint_subjects(&self) -> &[DistinguishedName] {
        &[]
    }

    fn verify_client_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _now: UnixTime,
    ) -> Result<ClientCertVerified, TlsError> {
        // Reject channels from unpaired devices at the TLS layer itself,
        // except during an open Pairing Attempt (SPEC section 5/12).
        // FR-10 Pause gates the same way.
        if self.shared.is_paused() {
            return Err(TlsError::InvalidCertificate(
                rustls::CertificateError::ApplicationVerificationFailure,
            ));
        }
        let attempt_open = self
            .shared
            .attempt
            .lock()
            .unwrap()
            .as_ref()
            .is_some_and(|attempt| attempt.is_open());
        if !attempt_open && !self.shared.has_paired_device() {
            return Err(TlsError::InvalidCertificate(
                rustls::CertificateError::ApplicationVerificationFailure,
            ));
        }
        *self.peer.lock().unwrap() = Some(end_entity.as_ref().to_vec());
        Ok(ClientCertVerified::assertion())
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<rustls::client::danger::HandshakeSignatureValid, TlsError> {
        rustls::crypto::verify_tls12_signature(
            message,
            cert,
            dss,
            &rustls::crypto::ring::default_provider().signature_verification_algorithms,
        )
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<rustls::client::danger::HandshakeSignatureValid, TlsError> {
        rustls::crypto::verify_tls13_signature(
            message,
            cert,
            dss,
            &rustls::crypto::ring::default_provider().signature_verification_algorithms,
        )
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        supported_schemes()
    }

    fn offer_client_auth(&self) -> bool {
        true
    }

    fn client_auth_mandatory(&self) -> bool {
        true
    }
}

fn supported_schemes() -> Vec<SignatureScheme> {
    vec![
        SignatureScheme::ECDSA_NISTP256_SHA256,
        SignatureScheme::ECDSA_NISTP384_SHA384,
        SignatureScheme::ED25519,
        SignatureScheme::RSA_PSS_SHA256,
    ]
}

fn server_config(
    identity: &Identity,
    peer: Arc<Mutex<Option<Vec<u8>>>>,
    shared: Arc<Shared>,
) -> Result<Arc<rustls::ServerConfig>, ControlError> {
    let _ = rustls::crypto::ring::default_provider().install_default();
    let verifier = Arc::new(CapturingVerifier { peer, shared });
    let config = rustls::ServerConfig::builder_with_protocol_versions(&[&rustls::version::TLS13])
        .with_client_cert_verifier(verifier)
        .with_single_cert(
            vec![CertificateDer::from(identity.cert_der().to_vec())],
            PrivateKeyDer::Pkcs8(identity.key_der().to_vec().into()),
        )?;
    Ok(Arc::new(config))
}

/// TLS client half, used by integration tests to speak the wire protocol.
#[cfg(test)]
pub fn test_client_config(cert_der: Vec<u8>, key_der: Vec<u8>) -> Arc<rustls::ClientConfig> {
    use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
    #[derive(Debug)]
    struct AnyServer;
    impl ServerCertVerifier for AnyServer {
        fn verify_server_cert(
            &self,
            _end_entity: &CertificateDer<'_>,
            _intermediates: &[CertificateDer<'_>],
            _server_name: &rustls::pki_types::ServerName<'_>,
            _ocsp_response: &[u8],
            _now: UnixTime,
        ) -> Result<ServerCertVerified, TlsError> {
            Ok(ServerCertVerified::assertion())
        }
        fn verify_tls12_signature(
            &self,
            message: &[u8],
            cert: &CertificateDer<'_>,
            dss: &DigitallySignedStruct,
        ) -> Result<HandshakeSignatureValid, TlsError> {
            rustls::crypto::verify_tls12_signature(
                message,
                cert,
                dss,
                &rustls::crypto::ring::default_provider().signature_verification_algorithms,
            )
        }
        fn verify_tls13_signature(
            &self,
            message: &[u8],
            cert: &CertificateDer<'_>,
            dss: &DigitallySignedStruct,
        ) -> Result<HandshakeSignatureValid, TlsError> {
            rustls::crypto::verify_tls13_signature(
                message,
                cert,
                dss,
                &rustls::crypto::ring::default_provider().signature_verification_algorithms,
            )
        }
        fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
            supported_schemes()
        }
    }
    let _ = rustls::crypto::ring::default_provider().install_default();
    Arc::new(
        rustls::ClientConfig::builder_with_protocol_versions(&[&rustls::version::TLS13])
            .dangerous()
            .with_custom_certificate_verifier(Arc::new(AnyServer))
            .with_client_auth_cert(
                vec![CertificateDer::from(cert_der)],
                PrivateKeyDer::Pkcs8(key_der.into()),
            )
            .expect("valid client certificate"),
    )
}

#[derive(Debug)]
pub enum ControlError {
    Io(std::io::Error),
    Tls(TlsError),
}

impl From<std::io::Error> for ControlError {
    fn from(value: std::io::Error) -> Self {
        Self::Io(value)
    }
}
impl From<TlsError> for ControlError {
    fn from(value: TlsError) -> Self {
        Self::Tls(value)
    }
}

pub struct ControlServer {
    stop: Arc<AtomicBool>,
    thread: Option<JoinHandle<()>>,
    addr: std::net::SocketAddr,
}

impl ControlServer {
    /// Start listening on `port`. The thread exits when `stop()` is called.
    pub fn start(port: u16, identity: Identity, shared: Arc<Shared>) -> Result<Self, ControlError> {
        Self::start_with_poll_interval(port, identity, shared, READ_POLL_INTERVAL)
    }

    /// Test seam: a short read-poll interval proves that a pause longer than
    /// the socket timeout does not close a live pairing session.
    pub fn start_with_poll_interval(
        port: u16,
        identity: Identity,
        shared: Arc<Shared>,
        poll: Duration,
    ) -> Result<Self, ControlError> {
        // Bind all local interfaces: mDNS advertises the LAN address, and a
        // Phone on the same subnet must be able to reach the control server.
        let listener = TcpListener::bind(("0.0.0.0", port))?;
        let addr = listener.local_addr()?;
        listener.set_nonblocking(true)?;
        let stop = Arc::new(AtomicBool::new(false));
        let thread_stop = stop.clone();
        let thread = thread::spawn(move || {
            while !thread_stop.load(Ordering::Relaxed) {
                match listener.accept() {
                    Ok((stream, _)) => {
                        // FR-04: every connection is served on its own thread
                        // so one half-open socket can never wedge the accept
                        // loop and block the same Phone's reconnect — the
                        // preemption in `resume` stays reachable (ADR-0004).
                        let shared = shared.clone();
                        let identity = identity.clone();
                        thread::spawn(move || {
                            if let Err(error) = serve_connection(stream, &identity, shared, poll) {
                                eprintln!("control connection ended: {error:?}");
                            }
                        });
                    }
                    Err(error) if error.kind() == std::io::ErrorKind::WouldBlock => {
                        thread::sleep(Duration::from_millis(50));
                    }
                    Err(error) => {
                        eprintln!("control accept failed: {error}");
                        break;
                    }
                }
            }
        });
        Ok(Self {
            stop,
            thread: Some(thread),
            addr,
        })
    }

    /// Bound address, useful when listening on port 0 in tests.
    pub fn local_addr(&self) -> std::net::SocketAddr {
        self.addr
    }

    pub fn stop(mut self) {
        self.stop.store(true, Ordering::Relaxed);
        if let Some(thread) = self.thread.take() {
            let _ = thread.join();
        }
    }
}

impl Drop for ControlServer {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Relaxed);
    }
}

/// Best-effort LAN address for the QR payload. Connecting a UDP socket does
/// not send any packets; it only asks the OS which interface would be used.
pub fn lan_address() -> String {
    if let Ok(socket) = std::net::UdpSocket::bind("0.0.0.0:0") {
        if socket.connect("8.8.8.8:80").is_ok() {
            if let Ok(address) = socket.local_addr() {
                let ip = address.ip();
                if !ip.is_loopback() && ip.is_ipv4() {
                    return ip.to_string();
                }
            }
        }
    }
    "127.0.0.1".to_owned()
}

pub fn now_ms() -> u128 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis()
}

fn serve_connection(
    mut stream: TcpStream,
    identity: &Identity,
    shared: Arc<Shared>,
    poll: Duration,
) -> Result<(), ControlError> {
    // The listener is non-blocking for its accept loop; accepted sockets on
    // Windows inherit that flag, so restore blocking mode for rustls I/O.
    stream.set_nonblocking(false)?;
    stream.set_write_timeout(Some(Duration::from_millis(ATTEMPT_TTL_MS as u64)))?;

    // One peer-certificate slot per connection: connections are served on
    // concurrent threads, and a shared slot would let one handshake capture
    // another connection's certificate as its Device Identity.
    let peer = Arc::new(Mutex::new(None));
    let config = server_config(identity, peer.clone(), shared.clone())?;
    let mut conn = rustls::ServerConnection::new(config)?;
    // Handshake first, with a generous bounded timeout -- NOT the poll
    // interval. The poll is a steady-state wakeup cadence; running
    // complete_io under it makes any >poll gap between handshake flights
    // (VM scheduling jitter on the issue #13 lab machine) fatal, which
    // killed resume connections before the Session exchange could
    // complete. A bounded timeout still reaps a peer that never speaks.
    stream.set_read_timeout(Some(HANDSHAKE_READ_TIMEOUT))?;
    conn.complete_io(&mut stream)?;
    // Steady state: a short poll is only a chance to re-check the Pairing
    // Attempt / Pause / idle rules, never a deadline for human input. The
    // attempt's two-minute expiry ends the session.
    stream.set_read_timeout(Some(poll))?;

    // The verifier has captured the peer certificate by now; prefer it over
    // transport metadata so the SAS is bound to the exact certificate DER.
    let mut session = ConnectionState::default();
    if let Some(der) = peer.lock().unwrap().clone() {
        session.phone_fp = (!der.is_empty()).then(|| fingerprint(&der));
        session.phone_cert_der = Some(der);
    }

    /// Ends the connection's Session when the connection drops — the running
    /// one if it still owns it, nothing if it was preempted (FR-04, ADR-0004).
    /// Held keys and mouse buttons are released on loss, not only on goodbye.
    struct SessionDropGuard<'a> {
        shared: &'a Shared,
        token: Option<SessionToken>,
    }
    impl Drop for SessionDropGuard<'_> {
        fn drop(&mut self) {
            if let Some(token) = self.token {
                self.shared.session_end(token);
            }
        }
    }
    let mut session_guard = SessionDropGuard {
        shared: &shared,
        token: session.token,
    };

    let mut pending = Vec::new();
    let mut scratch = [0u8; 4096];
    // Issue #24: pushed once, the first poll after this connection's
    // Session was preempted by another device.
    let mut preempted_notified = false;
    // Last time this connection heard from the Phone; a live Session silent
    // past SESSION_IDLE_TIMEOUT_MS ends here and the drop guard above
    // releases its held input (§8) — a clean TCP drop never has to arrive.
    let mut last_seen_ms = now_ms();
    loop {
        if conn.wants_read() {
            match conn.read_tls(&mut stream) {
                Ok(0) => break,
                Ok(_) => last_seen_ms = now_ms(),
                Err(error) if is_poll_timeout(&error) => {
                    // FR-10 Pause: stop serving a paused connection at the
                    // next poll instead of idling on its socket; the drop
                    // guard below ends its Session (already ended by
                    // set_paused, whose held-input release runs first).
                    if shared.is_paused() && session.token.is_none() {
                        break;
                    }
                    if session_timed_out(session.token, last_seen_ms, now_ms()) {
                        break;
                    }
                    if session.token.is_some() {
                        // Issue #24: preemption push — tell this Phone its
                        // Session was taken by another device BEFORE its
                        // next heartbeat, so a lost/raced heartbeat reply
                        // can never look like an ordinary drop and steal
                        // the Session back via a fresh resume. Best-effort:
                        // a failed push still leaves the heartbeat answer
                        // (`preempted`) as the backstop.
                        if !preempted_notified {
                            if let (Some(token), Some(fp)) = (session.token, session.phone_fp) {
                                if shared.session_preempted_by_other(token, &fp) {
                                    preempted_notified = true;
                                    let notice = Outbound::Error {
                                        v: PROTOCOL_VERSION,
                                        reason: "preempted".into(),
                                    };
                                    let mut encoded =
                                        serde_json::to_vec(&notice).unwrap_or_default();
                                    encoded.push(b'\n');
                                    let _ = conn.writer().write_all(&encoded);
                                    while conn.wants_write() {
                                        let _ = conn.write_tls(&mut stream);
                                    }
                                }
                            }
                        }
                        continue;
                    }
                    // Human pause between offer and submit: keep the session
                    // alive while the Pairing Attempt is still valid.
                    if shared.pairing_window_open(now_ms()) {
                        continue;
                    }
                    break;
                }
                Err(error) => return Err(ControlError::Io(error)),
            }
            conn.process_new_packets().map_err(ControlError::Tls)?;
        }

        loop {
            match conn.reader().read(&mut scratch) {
                Ok(0) => break,
                Ok(n) => pending.extend_from_slice(&scratch[..n]),
                Err(error) if error.kind() == std::io::ErrorKind::WouldBlock => break,
                Err(error) => return Err(ControlError::Io(error)),
            }
        }

        while let Some(position) = pending.iter().position(|byte| *byte == b'\n') {
            let line_bytes: Vec<u8> = pending.drain(..=position).collect();
            let line = String::from_utf8_lossy(&line_bytes).trim().to_owned();
            if line.is_empty() {
                continue;
            }
            let replies = handle_message(&shared, &mut session, now_ms(), &line);
            // A resume may have opened a Session on this connection; keep the
            // guard's token fresh so an I/O error while replying cannot leak
            // the just-opened Session.
            session_guard.token = session.token;
            for reply in replies {
                let mut encoded = serde_json::to_vec(&reply).unwrap_or_default();
                encoded.push(b'\n');
                conn.writer().write_all(&encoded)?;
                while conn.wants_write() {
                    conn.write_tls(&mut stream)?;
                }
            }
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::injector::RecordingInjector;
    use rustls::ClientConnection;

    use std::sync::atomic::AtomicU64;
    static TEST_DIR_N: AtomicU64 = AtomicU64::new(0);

    /// FR-12: the injector's tray error flows through `Shared` into the
    /// tray snapshot (so the tray can show "Input unavailable" instead of
    /// claiming a connection is working).
    #[test]
    fn injector_error_flows_into_the_tray_snapshot() {
        struct FailingInjector;
        impl InputInjector for FailingInjector {
            fn inject(&self, _event: InputEvent) {}
            fn status_error(&self) -> Option<String> {
                Some("Wayland input permission was revoked".into())
            }
        }
        let dir = std::env::temp_dir().join(format!(
            "kemon-injector-error-{}-{}",
            std::process::id(),
            TEST_DIR_N.fetch_add(1, std::sync::atomic::Ordering::Relaxed)
        ));
        let shared = Shared::new([7; 32], dir);
        assert_eq!(shared.injector_error(), None, "no injector, no error");
        assert_eq!(shared.tray_snapshot(0).injector_error, None);

        *shared.injector.lock().unwrap() =
            Some(Arc::new(RecordingInjector::new()) as Arc<dyn InputInjector>);
        assert_eq!(
            shared.injector_error(),
            None,
            "a healthy injector reports no error"
        );

        *shared.injector.lock().unwrap() =
            Some(Arc::new(FailingInjector) as Arc<dyn InputInjector>);
        assert_eq!(
            shared.injector_error().as_deref(),
            Some("Wayland input permission was revoked")
        );
        assert_eq!(
            shared.tray_snapshot(0).injector_error.as_deref(),
            Some("Wayland input permission was revoked")
        );
    }

    fn send(conn: &mut ClientConnection, stream: &mut TcpStream, message: &Inbound) {
        let mut bytes = serde_json::to_vec(message).unwrap();
        bytes.push(b'\n');
        conn.writer().write_all(&bytes).unwrap();
        while conn.wants_write() {
            conn.write_tls(stream).unwrap();
        }
    }

    fn receive(conn: &mut ClientConnection, stream: &mut TcpStream) -> Outbound {
        let mut line = String::new();
        loop {
            if conn.wants_read() {
                conn.read_tls(stream).unwrap();
                conn.process_new_packets().unwrap();
            }
            let mut byte = [0u8; 1];
            match conn.reader().read(&mut byte) {
                Ok(0) => {}
                Ok(_) => {
                    line.push(byte[0] as char);
                    if byte[0] == b'\n' {
                        return serde_json::from_str(line.trim()).expect("outbound message");
                    }
                }
                Err(error) if error.kind() == std::io::ErrorKind::WouldBlock => {}
                Err(error) => panic!("read failed: {error}"),
            }
        }
    }

    /// A TLS client with its own self-signed identity, pointed at a test server.
    fn connect_client(server: &ControlServer) -> (ClientConnection, TcpStream, Vec<u8>) {
        use rustls::pki_types::ServerName;

        let key = rcgen::KeyPair::generate().expect("client key");
        let cert = rcgen::CertificateParams::default()
            .self_signed(&key)
            .expect("client cert");
        let der = cert.der().as_ref().to_vec();
        let config = test_client_config(der.clone(), key.serialize_der());
        let addr = std::net::SocketAddr::new(
            std::net::IpAddr::V4(std::net::Ipv4Addr::LOCALHOST),
            server.local_addr().port(),
        );
        let mut stream = TcpStream::connect(addr).expect("connect");
        let conn = ClientConnection::new(config, ServerName::try_from("localhost").unwrap())
            .expect("client connection");
        let mut conn = conn;
        conn.complete_io(&mut stream).expect("handshake");
        (conn, stream, der)
    }

    fn hello_message(cert_der: &[u8]) -> Inbound {
        Inbound::Hello {
            v: PROTOCOL_VERSION,
            display_name: "Phone".into(),
            phone_cert: base64::engine::general_purpose::STANDARD.encode(cert_der),
        }
    }

    fn new_shared() -> Shared {
        // Unique per call, including across reruns: pid + counter +
        // timestamp nanos. A bare pid+counter reuses a previous run's
        // dir, whose leftover `paired.json` would load into a fresh
        // Shared and break "nothing paired yet" assertions (#25 review).
        let n = TEST_DIR_N.fetch_add(1, Ordering::Relaxed);
        let nanos = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let dir = std::env::temp_dir().join(format!(
            "kemon-shared-{}-{}-{}",
            std::process::id(),
            n,
            nanos
        ));
        Shared::new(fingerprint(b"pc cert"), dir)
    }

    fn nonce() -> [u8; 16] {
        [1u8; 16]
    }

    fn setup() -> (Shared, u128) {
        let shared = new_shared();
        shared.open_attempt(0, nonce());
        (shared, 1_000)
    }

    fn hello(cert: &str) -> String {
        serde_json::to_string(&Inbound::Hello {
            v: PROTOCOL_VERSION,
            display_name: "Phone".into(),
            phone_cert: cert.into(),
        })
        .unwrap()
    }

    fn submit(value: &str) -> String {
        serde_json::to_string(&Inbound::Submit {
            v: PROTOCOL_VERSION,
            value: value.into(),
        })
        .unwrap()
    }

    fn confirm() -> String {
        serde_json::to_string(&Inbound::Confirm {
            v: PROTOCOL_VERSION,
        })
        .unwrap()
    }

    fn resume() -> String {
        serde_json::to_string(&Inbound::Resume {
            v: PROTOCOL_VERSION,
        })
        .unwrap()
    }

    fn heartbeat() -> String {
        serde_json::to_string(&Inbound::Heartbeat {
            v: PROTOCOL_VERSION,
        })
        .unwrap()
    }

    fn revoke_msg() -> String {
        serde_json::to_string(&Inbound::Revoke {
            v: PROTOCOL_VERSION,
        })
        .unwrap()
    }

    fn input(payload: &str) -> String {
        serde_json::to_string(&Inbound::Input {
            v: PROTOCOL_VERSION,
            payload: payload.into(),
        })
        .unwrap()
    }

    /// FR-07: a text payload as the Phone sends it.
    fn text_payload(text: &str, delete_before: u32) -> String {
        serde_json::to_string(&InputPayload::Text {
            text: text.into(),
            delete_before,
        })
        .unwrap()
    }

    /// FR-05: a click payload as the Phone sends it.
    fn click(button: &str, down: bool) -> String {
        serde_json::to_string(&InputPayload::Mouse {
            button: match button {
                "left" => MouseWireButton::Left,
                _ => MouseWireButton::Right,
            },
            down,
        })
        .unwrap()
    }

    fn paired_shared() -> Shared {
        // No open Pairing Attempt: a Paired Device exists, bound to the
        // Phone whose certificate the TLS verifier captured.
        let shared = new_shared();
        let phone_fp = fingerprint(b"phone cert");
        shared.remember(PairedDevice {
            device_id: phone_fp,
            display_name: "Phone".into(),
            pc_fp: shared.pc_fp,
            movement_key: [0u8; 32],
            created_at_ms: 0,
        });
        shared
    }

    fn paired_session(cert: &[u8]) -> ConnectionState {
        ConnectionState {
            phone_cert_der: Some(cert.to_vec()),
            phone_fp: Some(fingerprint(cert)),
            ..Default::default()
        }
    }

    // FR-10: pausing from the tray stops the agent listening and accepting
    // input, without removing Paired Devices. These are the seams the tray
    // cycle (status text) and the pause gate are built on.
    #[test]
    fn paused_agent_rejects_new_handshakes_and_input_but_keeps_paired_devices() {
        use crate::injector::RecordingInjector;

        let (shared, now) = setup();
        let injector = Arc::new(RecordingInjector::new());
        *shared.injector.lock().unwrap() = Some(injector.clone() as Arc<_>);
        let phone_cert = b"phone cert";
        let mut paired = ConnectionState {
            phone_cert_der: Some(phone_cert.to_vec()),
            phone_fp: Some(fingerprint(phone_cert)),
            display_name: "Phone".into(),
            ..Default::default()
        };
        shared.remember(PairedDevice {
            device_id: fingerprint(phone_cert),
            display_name: "Phone".into(),
            pc_fp: shared.pc_fp,
            movement_key: [0; 32],
            created_at_ms: 0,
        });

        // A paired device with a live Session is the only input source.
        let mut session = ConnectionState {
            phone_fp: Some(fingerprint(phone_cert)),
            ..Default::default()
        };
        let replies = handle_message(
            &shared,
            &mut session,
            now,
            &serde_json::to_string(&Inbound::Resume {
                v: PROTOCOL_VERSION,
            })
            .unwrap(),
        );
        assert!(matches!(
            replies.first(),
            Some(Outbound::ResumeResult { accepted: true, .. })
        ));

        shared.set_paused(true);
        assert!(shared.is_paused());

        // Input from the live Session is rejected while paused and never
        // reaches the injector.
        let before = injector.events().len();
        let replies = handle_message(
            &shared,
            &mut session,
            now,
            &serde_json::to_string(&Inbound::Input {
                v: PROTOCOL_VERSION,
                payload: r#"{"kind":"mouse","button":"left","down":true}"#.into(),
            })
            .unwrap(),
        );
        assert_eq!(
            replies,
            vec![Outbound::Error {
                v: PROTOCOL_VERSION,
                reason: "paused".into()
            }]
        );
        assert_eq!(injector.events().len(), before);

        // A new handshake is rejected while paused even though the Phone is
        // already paired (channel_gate itself is pause-agnostic).
        let replies = handle_message(
            &shared,
            &mut paired,
            now,
            &serde_json::to_string(&Inbound::Resume {
                v: PROTOCOL_VERSION,
            })
            .unwrap(),
        );
        assert!(matches!(
            replies.first(),
            Some(Outbound::ResumeResult {
                accepted: false,
                ..
            })
        ));

        let hello = hello_message(b"pending phone cert");
        let mut pending = ConnectionState {
            phone_cert_der: Some(b"pending phone cert".to_vec()),
            ..Default::default()
        };
        let replies = handle_message(
            &shared,
            &mut pending,
            now,
            &serde_json::to_string(&hello).unwrap(),
        );
        assert_eq!(
            replies,
            vec![Outbound::Error {
                v: PROTOCOL_VERSION,
                reason: "paused".into()
            }]
        );

        // Unpausing keeps the paired device; the Phone opens a fresh Session
        // (FR-04 resume) before input flows again — the pause ended the old
        // Session, so nothing is held and the stale token is dead.
        shared.set_paused(false);
        assert!(!shared.is_paused());
        let replies = handle_message(
            &shared,
            &mut session,
            now,
            &serde_json::to_string(&Inbound::Resume {
                v: PROTOCOL_VERSION,
            })
            .unwrap(),
        );
        assert!(matches!(
            replies.first(),
            Some(Outbound::ResumeResult { accepted: true, .. })
        ));
        let replies = handle_message(
            &shared,
            &mut session,
            now,
            &serde_json::to_string(&Inbound::Input {
                v: PROTOCOL_VERSION,
                payload: r#"{"kind":"mouse","button":"left","down":true}"#.into(),
            })
            .unwrap(),
        );
        assert!(replies.is_empty());
        assert!(injector.events().len() > before);
        assert!(shared.is_paired(&fingerprint(phone_cert)));
    }

    #[test]
    fn tray_snapshot_reflects_pause_pairing_session_and_paired_devices() {
        use crate::tray::TraySnapshot;

        let (shared, now) = setup();
        let phone_cert = b"phone cert";
        let device = PairedDevice {
            device_id: fingerprint(phone_cert),
            display_name: "Phone".into(),
            pc_fp: shared.pc_fp,
            movement_key: [0; 32],
            created_at_ms: 0,
        };
        shared.remember(device.clone());

        let mut session = ConnectionState {
            phone_fp: Some(fingerprint(phone_cert)),
            ..Default::default()
        };
        handle_message(
            &shared,
            &mut session,
            now,
            &serde_json::to_string(&Inbound::Resume {
                v: PROTOCOL_VERSION,
            })
            .unwrap(),
        );

        let snap: TraySnapshot = shared.tray_snapshot(now);
        assert!(!snap.paused);
        assert!(snap.pairing_open);
        assert_eq!(snap.active_device_id, Some(device.device_id));
        assert_eq!(snap.paired, vec![device.clone()]);

        shared.set_paused(true);
        let snap: TraySnapshot = shared.tray_snapshot(now);
        assert!(snap.paused);
        // Pausing ends the live Session (§8): no active device survives it.
        assert_eq!(snap.active_device_id, None);
    }

    // FR-10 review fix: pausing must release held input (SPEC §8/§12,
    // ADR-0004). The held Ctrl is injected as a release by set_paused, and
    // the Session is gone, so nothing is held when the agent resumes.
    #[test]
    fn pausing_releases_held_input_and_ends_the_session() {
        use crate::injector::{InputEvent, Modifier, RecordingInjector};

        let (shared, now) = setup();
        let injector = Arc::new(RecordingInjector::new());
        *shared.injector.lock().unwrap() = Some(injector.clone() as Arc<_>);
        let phone_cert = b"phone cert";
        shared.remember(PairedDevice {
            device_id: fingerprint(phone_cert),
            display_name: "Phone".into(),
            pc_fp: shared.pc_fp,
            movement_key: [0; 32],
            created_at_ms: 0,
        });

        let mut session = ConnectionState {
            phone_fp: Some(fingerprint(phone_cert)),
            ..Default::default()
        };
        handle_message(
            &shared,
            &mut session,
            now,
            &serde_json::to_string(&Inbound::Resume {
                v: PROTOCOL_VERSION,
            })
            .unwrap(),
        );
        // Hold Ctrl inside the Session.
        handle_message(
            &shared,
            &mut session,
            now,
            &serde_json::to_string(&Inbound::Input {
                v: PROTOCOL_VERSION,
                payload: r#"{"kind":"key","key":"ctrl","down":true}"#.into(),
            })
            .unwrap(),
        );
        assert_eq!(
            injector.events().len(),
            1,
            "Ctrl press reached the injector"
        );

        shared.set_paused(true);

        // The Session is ended and the held Ctrl was released through the
        // injector — nothing stays down while paused.
        assert!(shared.session.lock().unwrap().active().is_none());
        assert!(injector.events().iter().any(|event| matches!(
            event,
            InputEvent::Modifier {
                modifier: Modifier::Ctrl,
                down: false
            }
        )));
    }

    #[test]
    fn wire_messages_use_the_camel_case_field_names_from_the_protocol_doc() {
        let hello = serde_json::to_value(Inbound::Hello {
            v: PROTOCOL_VERSION,
            display_name: "Phone".into(),
            phone_cert: "AQID".into(),
        })
        .unwrap();
        assert_eq!(hello["displayName"], "Phone");
        assert_eq!(hello["phoneCert"], "AQID");

        let result = serde_json::to_value(Outbound::SubmitResult {
            v: PROTOCOL_VERSION,
            accepted: true,
            attempts_remaining: 5,
            reason: None,
        })
        .unwrap();
        assert_eq!(result["attemptsRemaining"], 5);

        let success = serde_json::to_value(Outbound::Success {
            v: PROTOCOL_VERSION,
            device_id: "aa".into(),
        })
        .unwrap();
        assert_eq!(success["deviceId"], "aa");
    }

    #[test]
    fn hello_without_an_open_attempt_is_rejected() {
        let shared = new_shared();
        let mut session = ConnectionState {
            phone_cert_der: Some(b"phone cert".to_vec()),
            ..Default::default()
        };
        let cert = base64::engine::general_purpose::STANDARD.encode(b"phone cert");
        assert_eq!(
            handle_message(&shared, &mut session, 1_000, &hello(&cert)),
            error("no-open-attempt"),
        );
    }

    #[test]
    fn a_phone_cancel_aborts_the_attempt_for_good() {
        // Issue #23 (Q13, AC4): after a Phone cancel the code is unusable —
        // a fresh hello is rejected and the tray confirmation is gone.
        let (shared, now) = setup();
        let mut session = ConnectionState {
            phone_cert_der: Some(b"phone cert".to_vec()),
            ..Default::default()
        };
        let cert = base64::engine::general_purpose::STANDARD.encode(b"phone cert");
        handle_message(&shared, &mut session, now, &hello(&cert));
        let phone_fp = fingerprint(b"phone cert");
        let expected = verification_value(&shared.pc_fp, &phone_fp, &nonce());
        handle_message(&shared, &mut session, now, &submit(&expected));

        let cancel = serde_json::to_string(&Inbound::Cancel {
            v: PROTOCOL_VERSION,
        })
        .unwrap();
        assert_eq!(
            handle_message(&shared, &mut session, now + 1, &cancel),
            vec![]
        );
        assert!(shared.attempt.lock().unwrap().is_none());
        assert!(!shared.pc_confirm(now + 2));

        let mut fresh = ConnectionState {
            phone_cert_der: Some(b"phone cert".to_vec()),
            ..Default::default()
        };
        assert_eq!(
            handle_message(&shared, &mut fresh, now + 3, &hello(&cert)),
            error("no-open-attempt"),
        );
    }

    #[test]
    fn hello_reanchors_the_attempt_expiry() {
        // Issue #23 (Q10): the agent clock starts at Phone hello, matching
        // the Phone countdown, not at tray-open.
        let shared = new_shared();
        shared.open_attempt(0, nonce());
        let mut session = ConnectionState {
            phone_cert_der: Some(b"phone cert".to_vec()),
            ..Default::default()
        };
        let cert = base64::engine::general_purpose::STANDARD.encode(b"phone cert");
        handle_message(&shared, &mut session, 60_000, &hello(&cert));
        let phone_fp = fingerprint(b"phone cert");
        let expected = verification_value(&shared.pc_fp, &phone_fp, &nonce());
        // 150 s is past the tray-open expiry but inside the hello-anchored one.
        assert_eq!(
            handle_message(&shared, &mut session, 150_000, &submit(&expected)),
            vec![Outbound::SubmitResult {
                v: PROTOCOL_VERSION,
                accepted: true,
                attempts_remaining: MAX_WRONG_CODES,
                reason: None,
            }],
        );
    }

    #[test]
    fn hello_after_the_pre_hello_expiry_is_rejected() {
        // Issue #23 AC6: an attempt left waiting >2 minutes before the Phone
        // connects is expired pre-hello.
        let shared = new_shared();
        shared.open_attempt(0, nonce());
        let mut session = ConnectionState {
            phone_cert_der: Some(b"phone cert".to_vec()),
            ..Default::default()
        };
        let cert = base64::engine::general_purpose::STANDARD.encode(b"phone cert");
        assert_eq!(
            handle_message(&shared, &mut session, ATTEMPT_TTL_MS, &hello(&cert)),
            error("no-open-attempt"),
        );
    }

    #[test]
    fn wrong_values_count_down_until_the_attempt_ends() {
        let (shared, now) = setup();
        let mut session = ConnectionState {
            phone_cert_der: Some(b"phone cert".to_vec()),
            ..Default::default()
        };
        let phone = b"phone cert";
        let cert = base64::engine::general_purpose::STANDARD.encode(phone);
        handle_message(&shared, &mut session, now, &hello(&cert));

        for remaining in (1..=4).rev() {
            assert_eq!(
                handle_message(&shared, &mut session, now, &submit("000000")),
                vec![Outbound::SubmitResult {
                    v: PROTOCOL_VERSION,
                    accepted: false,
                    attempts_remaining: remaining,
                    reason: Some("wrong-value".into()),
                }],
            );
        }
        assert_eq!(
            handle_message(&shared, &mut session, now, &submit("000000")),
            error("too-many-attempts"),
        );
        // Issue #25: exhaustion *closes* the attempt (D3 shows its
        // terminal phase) rather than discarding it.
        assert!(!shared.attempt.lock().unwrap().as_ref().unwrap().is_open());
    }

    #[test]
    fn a_correct_value_alone_does_not_create_a_paired_device() {
        let (shared, now) = setup();
        let mut session = ConnectionState {
            phone_cert_der: Some(b"phone cert".to_vec()),
            ..Default::default()
        };
        let phone = b"phone cert";
        let cert = base64::engine::general_purpose::STANDARD.encode(phone);
        handle_message(&shared, &mut session, now, &hello(&cert));
        let phone_fp = fingerprint(phone);
        let expected = verification_value(&shared.pc_fp, &phone_fp, &nonce());
        assert_eq!(
            handle_message(&shared, &mut session, now, &submit(&expected)),
            vec![Outbound::SubmitResult {
                v: PROTOCOL_VERSION,
                accepted: true,
                attempts_remaining: MAX_WRONG_CODES,
                reason: None,
            }],
        );
        assert_eq!(
            handle_message(&shared, &mut session, now, &confirm()),
            error("awaiting-pc-confirm"),
        );
        assert!(shared.paired.lock().unwrap().is_empty());
    }

    #[test]
    fn phone_confirm_before_the_pc_click_still_succeeds_after_the_click() {
        let (shared, now) = setup();
        let mut session = ConnectionState {
            phone_cert_der: Some(b"phone cert".to_vec()),
            ..Default::default()
        };
        let cert = base64::engine::general_purpose::STANDARD.encode(b"phone cert");
        handle_message(&shared, &mut session, now, &hello(&cert));
        let phone_fp = fingerprint(b"phone cert");
        let expected = verification_value(&shared.pc_fp, &phone_fp, &nonce());
        assert_eq!(
            handle_message(&shared, &mut session, now, &submit(&expected)),
            vec![Outbound::SubmitResult {
                v: PROTOCOL_VERSION,
                accepted: true,
                attempts_remaining: MAX_WRONG_CODES,
                reason: None,
            }],
        );
        assert_eq!(
            handle_message(&shared, &mut session, now + 1, &confirm()),
            error("awaiting-pc-confirm"),
        );
        assert!(shared.paired.lock().unwrap().is_empty());

        // The PC clicks Confirm after the Phone already submitted. The Phone
        // retries Confirm on the same connection and succeeds.
        assert!(shared.pc_confirm(now + 2));
        assert_eq!(
            handle_message(&shared, &mut session, now + 3, &confirm()),
            vec![Outbound::Success {
                v: PROTOCOL_VERSION,
                device_id: super::hex(&phone_fp),
            }],
        );
        assert_eq!(shared.paired.lock().unwrap().len(), 1);
    }

    #[test]
    fn explicit_pc_confirmation_completes_pairing_and_binds_device_identity() {
        let (shared, now) = setup();
        let callbacks = Arc::new(Mutex::new(Vec::new()));
        let seen = callbacks.clone();
        shared
            .on_paired
            .lock()
            .unwrap()
            .push(Box::new(move |device| {
                seen.lock().unwrap().push(device);
            }));
        let mut session = ConnectionState {
            phone_cert_der: Some(b"phone cert".to_vec()),
            ..Default::default()
        };
        let phone = b"phone cert";
        let cert = base64::engine::general_purpose::STANDARD.encode(phone);
        handle_message(&shared, &mut session, now, &hello(&cert));
        let phone_fp = fingerprint(phone);
        let expected = verification_value(&shared.pc_fp, &phone_fp, &nonce());
        handle_message(&shared, &mut session, now, &submit(&expected));
        assert!(shared.pc_confirm(now + 1));
        assert_eq!(
            handle_message(&shared, &mut session, now + 2, &confirm()),
            vec![Outbound::Success {
                v: PROTOCOL_VERSION,
                device_id: super::hex(&phone_fp),
            }],
        );
        let paired = shared
            .paired
            .lock()
            .unwrap()
            .first()
            .cloned()
            .expect("paired device");
        assert_eq!(paired.device_id, phone_fp);
        assert_eq!(paired.display_name, "Phone");
        assert!(!callbacks.lock().unwrap().is_empty());
    }

    #[test]
    fn pairing_state_tracks_the_attempt_for_d3() {
        // Issue #25/D3: the page reads one state getter — waiting (no
        // hello yet), hello seen (name/value/countdown live), awaiting
        // confirmation after the verified submission, done after the PC
        // confirms, and gone again on cancel/expiry/completion.
        let shared = new_shared();
        let at = |shared: &Shared, now: u128| shared.pairing_state(now);

        // No attempt at all.
        assert_eq!(at(&shared, 0).phase, PairingPhase::NoAttempt);
        shared.open_attempt(0, nonce());
        let view = at(&shared, 1_000);
        assert_eq!(view.phase, PairingPhase::WaitingForPhone);
        assert_eq!(view.expires_in_ms, Some(ATTEMPT_TTL_MS - 1_000));

        let mut session = ConnectionState {
            phone_cert_der: Some(b"phone cert".to_vec()),
            ..Default::default()
        };
        let cert = base64::engine::general_purpose::STANDARD.encode(b"phone cert");
        handle_message(&shared, &mut session, 2_000, &hello(&cert));
        let phone_fp = fingerprint(b"phone cert");
        let expected = verification_value(&shared.pc_fp, &phone_fp, &nonce());
        let view = at(&shared, 2_000);
        assert_eq!(view.phase, PairingPhase::AwaitingSubmission);
        assert_eq!(view.display_name.as_deref(), Some("Phone"));
        assert_eq!(view.value.as_deref(), Some(expected.as_str()));
        assert_eq!(
            view.expires_in_ms,
            Some(ATTEMPT_TTL_MS),
            "clock anchored at hello"
        );

        handle_message(&shared, &mut session, 3_000, &submit(&expected));
        assert_eq!(at(&shared, 3_000).phase, PairingPhase::AwaitingConfirmation);

        assert!(shared.pc_confirm(4_000));
        assert_eq!(at(&shared, 4_000).phase, PairingPhase::Confirmed);

        // The Phone finishes: the attempt is closed (not discarded) so
        // D3 keeps showing its terminal "done" phase until the next
        // attempt overwrites it (issue #25 review c2).
        handle_message(&shared, &mut session, 5_000, &confirm());
        assert_eq!(at(&shared, 5_000).phase, PairingPhase::Confirmed);
    }

    #[test]
    fn pairing_state_expires_and_clears_on_cancel() {
        let shared = new_shared();
        shared.open_attempt(0, nonce());
        let mut session = ConnectionState {
            phone_cert_der: Some(b"phone cert".to_vec()),
            ..Default::default()
        };
        let cert = base64::engine::general_purpose::STANDARD.encode(b"phone cert");
        handle_message(&shared, &mut session, 0, &hello(&cert));
        let phone_fp = fingerprint(b"phone cert");
        let expected = verification_value(&shared.pc_fp, &phone_fp, &nonce());
        handle_message(&shared, &mut session, 0, &submit(&expected));
        assert_eq!(
            shared.pairing_state(9_999).phase,
            PairingPhase::AwaitingConfirmation
        );
        // Expiry (hello-anchored): the view reports Expired, not awaiting,
        // so Confirm re-disables and D3 shows New code.
        assert_eq!(
            shared.pairing_state(ATTEMPT_TTL_MS).phase,
            PairingPhase::Expired
        );
        assert_eq!(shared.pairing_state(ATTEMPT_TTL_MS).expires_in_ms, Some(0));

        // A fresh attempt cancelled by the Phone clears the view entirely.
        shared.open_attempt(0, nonce());
        let mut session = ConnectionState {
            phone_cert_der: Some(b"phone cert".to_vec()),
            ..Default::default()
        };
        handle_message(&shared, &mut session, 0, &hello(&cert));
        handle_message(
            &shared,
            &mut session,
            0,
            &serde_json::to_string(&Inbound::Cancel {
                v: PROTOCOL_VERSION,
            })
            .unwrap(),
        );
        assert_eq!(shared.pairing_state(0).phase, PairingPhase::NoAttempt);
    }

    #[test]
    fn tray_request_input_permission_again_reaches_the_injector() {
        // Issue #25/Q29 (AC3 seam): the tray's "Request input permission
        // again" delegates to the registered injector's permission request hook —
        // the Wayland portal re-prompt happens in-process, no restart.
        // Without an injector it is a logged no-op (never a panic).
        use crate::injector::RecordingInjector;
        let shared = new_shared();
        shared.request_input_permission_again();
        let injector = Arc::new(RecordingInjector::new());
        *shared.injector.lock().unwrap() = Some(injector.clone() as Arc<_>);
        shared.request_input_permission_again();
        assert_eq!(injector.permission_request_count(), 1);
    }

    #[test]
    fn pc_confirmation_cannot_precede_the_dialog() {
        // Q10 amended by #25: the gate is the locally-verified Phone
        // submission, not the dialog having been shown. Opening an attempt
        // (tray "Show pairing code") is not enough — the Phone must have
        // said hello and submitted the correct value first.
        let shared = new_shared();
        shared.open_attempt(0, nonce());
        assert!(!shared.pc_confirm(1_000), "no hello/submission yet");
        assert!(!shared.tray_snapshot(1_000).awaiting_confirmation);
    }

    #[test]
    fn a_confirm_after_expiry_is_rejected() {
        let (shared, _now) = setup();
        let mut session = ConnectionState {
            phone_cert_der: Some(b"phone cert".to_vec()),
            ..Default::default()
        };
        let cert = base64::engine::general_purpose::STANDARD.encode(b"phone cert");
        handle_message(&shared, &mut session, 1_000, &hello(&cert));
        let phone_fp = fingerprint(b"phone cert");
        let expected = verification_value(&shared.pc_fp, &phone_fp, &nonce());
        handle_message(&shared, &mut session, 1_000, &submit(&expected));
        assert!(shared.pc_confirm(1_001));
        assert_eq!(
            handle_message(&shared, &mut session, 1_000 + ATTEMPT_TTL_MS, &confirm()),
            error("attempt-expired"),
        );
        assert!(shared.paired.lock().unwrap().is_empty());
    }

    #[test]
    fn tls_13_handshake_completes_the_pairing_over_a_real_socket() {
        let dir = std::env::temp_dir().join(format!("kemon-ctl-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let identity = Identity::load_or_create(&dir).expect("identity");
        let shared = Arc::new(Shared::new(identity.fingerprint(), dir.clone()));
        shared.open_attempt(now_ms(), nonce());
        let server = ControlServer::start(0, identity.clone(), shared.clone()).expect("server");

        let (mut conn, mut stream, client_cert_der) = connect_client(&server);
        let client_fp = fingerprint(&client_cert_der);

        send(&mut conn, &mut stream, &hello_message(&client_cert_der));
        let offer = receive(&mut conn, &mut stream);
        let Outbound::Offer { nonce, .. } = offer else {
            panic!("expected offer, got {offer:?}");
        };
        let nonce_bytes = base64::engine::general_purpose::STANDARD
            .decode(nonce)
            .expect("nonce");
        let nonce_array: [u8; 16] = nonce_bytes.try_into().expect("16-byte nonce");
        let expected = verification_value(&identity.fingerprint(), &client_fp, &nonce_array);

        send(
            &mut conn,
            &mut stream,
            &Inbound::Submit {
                v: PROTOCOL_VERSION,
                value: expected,
            },
        );
        assert_eq!(
            receive(&mut conn, &mut stream),
            Outbound::SubmitResult {
                v: PROTOCOL_VERSION,
                accepted: true,
                attempts_remaining: MAX_WRONG_CODES,
                reason: None,
            },
        );

        assert!(shared.pc_confirm(now_ms()));
        send(
            &mut conn,
            &mut stream,
            &Inbound::Confirm {
                v: PROTOCOL_VERSION,
            },
        );
        assert_eq!(
            receive(&mut conn, &mut stream),
            Outbound::Success {
                v: PROTOCOL_VERSION,
                device_id: super::hex(&client_fp),
            },
        );

        drop(conn);
        drop(stream);
        server.stop();
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn pairing_traffic_never_reaches_the_injector() {
        let (shared, now) = setup();
        let mut session = ConnectionState {
            phone_cert_der: Some(b"phone cert".to_vec()),
            ..Default::default()
        };
        let phone = b"phone cert";
        let cert = base64::engine::general_purpose::STANDARD.encode(phone);
        handle_message(&shared, &mut session, now, &hello(&cert));
        let phone_fp = fingerprint(phone);
        let expected = verification_value(&shared.pc_fp, &phone_fp, &nonce());
        handle_message(&shared, &mut session, now, &submit(&expected));
        shared.pc_confirm(now + 1);
        handle_message(&shared, &mut session, now + 2, &confirm());

        // Input needs an open Session (`resume`), which pairing alone never
        // opened on this connection: the gate rejects it before the injector.
        let input = input(&click("left", true));
        assert_eq!(
            handle_message(&shared, &mut session, now, &input),
            error("no-session"),
        );
        assert_eq!(*shared.injector_calls.lock().unwrap(), 0);

        // After an explicit resume the same input is forwarded.
        handle_message(&shared, &mut session, now, &resume());
        handle_message(&shared, &mut session, now, &input);
        assert_eq!(*shared.injector_calls.lock().unwrap(), 1);

        shared.revoke();
        assert_eq!(
            handle_message(&shared, &mut session, now, &input),
            error("unpaired"),
        );
        assert_eq!(*shared.injector_calls.lock().unwrap(), 1);
    }

    #[test]
    fn a_wedged_connection_never_blocks_a_concurrent_reconnect() {
        // FR-04/ADR-0004 regression: after a Wi-Fi drop the PC may hold a
        // half-open connection that no one will close. It must never stop
        // the same Phone's fresh `resume` from being served.
        let dir = std::env::temp_dir().join(format!("kemon-wedge-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let identity = Identity::load_or_create(&dir).expect("identity");
        let shared = Arc::new(Shared::new(identity.fingerprint(), dir.clone()));
        // A Paired Device exists from an earlier pairing, so the TLS verifier
        // accepts a client handshake without an open Pairing Attempt.
        shared.remember(PairedDevice {
            device_id: fingerprint(b"placeholder phone"),
            display_name: "Phone".into(),
            pc_fp: shared.pc_fp,
            movement_key: [0u8; 32],
            created_at_ms: 0,
        });
        let server = ControlServer::start(0, identity.clone(), shared.clone()).expect("server");

        // Phone A connected once and then wedged: no traffic, no FIN, ever.
        let (_conn_a, _stream_a, _cert_a) = connect_client(&server);

        // The same Phone reconnects with a fresh certificate while A is
        // still wedged, and its resume must go through.
        let (mut conn_b, mut stream_b, cert_b) = connect_client(&server);
        shared.remember(PairedDevice {
            device_id: fingerprint(&cert_b),
            display_name: "Phone".into(),
            pc_fp: shared.pc_fp,
            movement_key: [0u8; 32],
            created_at_ms: 0,
        });
        send(
            &mut conn_b,
            &mut stream_b,
            &Inbound::Resume {
                v: PROTOCOL_VERSION,
            },
        );
        let Outbound::ResumeResult { accepted: true, .. } = receive(&mut conn_b, &mut stream_b)
        else {
            panic!("expected an accepted resume");
        };

        // The fresh Session carries input while the wedged one idles.
        send(
            &mut conn_b,
            &mut stream_b,
            &Inbound::Input {
                v: PROTOCOL_VERSION,
                payload: click("left", true),
            },
        );
        let mut forwarded = false;
        for _ in 0..50 {
            if *shared.injector_calls.lock().unwrap() == 1 {
                forwarded = true;
                break;
            }
            thread::sleep(Duration::from_millis(20));
        }
        assert!(
            forwarded,
            "input from the fresh Session never reached the injector"
        );

        drop(conn_b);
        drop(stream_b);
        server.stop();
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn a_pause_longer_than_the_read_poll_keeps_the_pairing_session_alive() {
        // Old behaviour: a 5-second read timeout ended the connection while
        // the user was still reading the PC dialog. Here the poll is 20 ms and
        // the pause is 120 ms — far longer than the timeout — yet the same
        // connection must survive through submit, confirm and success.
        let dir = std::env::temp_dir().join(format!("kemon-pause-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let identity = Identity::load_or_create(&dir).expect("identity");
        let shared = Arc::new(Shared::new(identity.fingerprint(), dir.clone()));
        shared.open_attempt(now_ms(), nonce());
        let server = ControlServer::start_with_poll_interval(
            0,
            identity.clone(),
            shared.clone(),
            Duration::from_millis(20),
        )
        .expect("server");

        let (mut conn, mut stream, client_cert_der) = connect_client(&server);
        let client_fp = fingerprint(&client_cert_der);
        send(&mut conn, &mut stream, &hello_message(&client_cert_der));
        let Outbound::Offer { nonce, .. } = receive(&mut conn, &mut stream) else {
            panic!("expected offer");
        };
        let nonce_array: [u8; 16] = base64::engine::general_purpose::STANDARD
            .decode(nonce)
            .expect("nonce")
            .try_into()
            .expect("16-byte nonce");
        let expected = verification_value(&identity.fingerprint(), &client_fp, &nonce_array);

        // Human pause: longer than five seconds in production; scaled down here
        // via the injected poll interval so the test stays fast.
        std::thread::sleep(Duration::from_millis(120));
        assert!(shared.pairing_window_open(now_ms()));

        send(
            &mut conn,
            &mut stream,
            &Inbound::Submit {
                v: PROTOCOL_VERSION,
                value: expected.clone(),
            },
        );
        assert_eq!(
            receive(&mut conn, &mut stream),
            Outbound::SubmitResult {
                v: PROTOCOL_VERSION,
                accepted: true,
                attempts_remaining: MAX_WRONG_CODES,
                reason: None,
            },
        );

        assert!(shared.pc_confirm(now_ms()));
        send(
            &mut conn,
            &mut stream,
            &Inbound::Confirm {
                v: PROTOCOL_VERSION,
            },
        );
        assert_eq!(
            receive(&mut conn, &mut stream),
            Outbound::Success {
                v: PROTOCOL_VERSION,
                device_id: super::hex(&client_fp),
            },
        );
        assert_eq!(shared.paired.lock().unwrap().len(), 1);

        drop(conn);
        drop(stream);
        server.stop();
        std::fs::remove_dir_all(&dir).ok();
    }

    /// Issue #13 GNOME lab regression (second finding): after pairing
    /// succeeds the agent showed "Connected" in the tray while the Phone
    /// stayed on "reconnecting" and kept opening/closing control
    /// connections (`control connection ended: Io(UnexpectedEof)`). The
    /// Session resume/heartbeat exchange must complete over a real socket
    /// even when idle poll ticks (Windows TimedOut / Linux WouldBlock)
    /// happen before and between messages -- an idle tick must never eat
    /// a reply that was already written to the TLS writer.
    #[test]
    fn resume_and_heartbeat_survive_idle_poll_ticks_over_a_real_socket() {
        let dir = std::env::temp_dir().join(format!("kemon-resume-poll-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let identity = Identity::load_or_create(&dir).expect("identity");
        let shared = Arc::new(Shared::new(identity.fingerprint(), dir.clone()));
        // 20 ms poll: idle ticks fire constantly. The client socket gets a
        // bounded timeout so a lost reply fails the test instead of hanging.
        let server = ControlServer::start_with_poll_interval(
            0,
            identity.clone(),
            shared.clone(),
            Duration::from_millis(1),
        )
        .expect("server");

        // The Paired Device must exist before the client connects (the TLS
        // verifier gates unpaired channels), so derive the client's
        // identity first, seed it, then connect.
        let key = rcgen::KeyPair::generate().expect("client key");
        let cert = rcgen::CertificateParams::default()
            .self_signed(&key)
            .expect("client cert");
        let client_cert_der = cert.der().as_ref().to_vec();
        let client_fp = fingerprint(&client_cert_der);
        shared.remember(PairedDevice {
            device_id: client_fp,
            display_name: "Phone".into(),
            pc_fp: shared.pc_fp,
            movement_key: [0u8; 32],
            created_at_ms: 0,
        });
        let config = test_client_config(client_cert_der.clone(), key.serialize_der());
        let addr = std::net::SocketAddr::new(
            std::net::IpAddr::V4(std::net::Ipv4Addr::LOCALHOST),
            server.local_addr().port(),
        );
        let mut stream = TcpStream::connect(addr).expect("connect");
        stream
            .set_read_timeout(Some(Duration::from_secs(5)))
            .expect("client read timeout");
        let mut conn = rustls::ClientConnection::new(
            config,
            rustls::pki_types::ServerName::try_from("localhost").unwrap(),
        )
        .expect("client connection");
        conn.complete_io(&mut stream).expect("handshake");

        // Idle poll ticks BEFORE resume (the lab: the Phone reconnects and
        // waits while the agent polls its idle socket). At a 1 ms poll
        // this forces thousands of ticks around every message -- the
        // production 250 ms poll on Linux surfaces the same ticks as
        // WouldBlock instead of TimedOut.
        std::thread::sleep(Duration::from_millis(150));

        send(
            &mut conn,
            &mut stream,
            &Inbound::Resume {
                v: PROTOCOL_VERSION,
            },
        );
        let reply = receive(&mut conn, &mut stream);
        let epoch = match reply {
            Outbound::ResumeResult {
                accepted: true,
                epoch: Some(epoch),
                ..
            } => epoch,
            other => panic!("expected accepted resume_result, got {other:?}"),
        };
        assert!(epoch > 0, "accepted resume carries the movement epoch");
        assert!(
            shared.session.lock().unwrap().active().is_some(),
            "agent believes a Session is live"
        );

        // Heartbeats across several idle ticks (first one immediate, like
        // the Phone loop): each must be answered on the same connection.
        for round in 0..30 {
            if round > 0 {
                std::thread::sleep(Duration::from_millis(50));
            }
            send(
                &mut conn,
                &mut stream,
                &Inbound::Heartbeat {
                    v: PROTOCOL_VERSION,
                },
            );
            assert_eq!(
                receive(&mut conn, &mut stream),
                Outbound::HeartbeatResult {
                    v: PROTOCOL_VERSION
                },
                "heartbeat {round} answered on the same connection",
            );
        }
        assert!(
            shared.session.lock().unwrap().active().is_some(),
            "Session still live after heartbeats"
        );

        drop(conn);
        drop(stream);
        server.stop();
        std::fs::remove_dir_all(&dir).ok();
    }

    /// The handshake must survive a flight gap longer than the poll
    /// interval: the poll timeout is a loop wakeup cadence, never a
    /// handshake deadline. Regression for the issue #13 GNOME lab
    /// Session failure (resume connections dying while the agent's
    /// complete_io ran under the 250 ms poll read timeout).
    #[test]
    fn handshake_survives_a_flight_gap_longer_than_the_poll_interval() {
        let dir = std::env::temp_dir().join(format!("kemon-hs-gap-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let identity = Identity::load_or_create(&dir).expect("identity");
        let shared = Arc::new(Shared::new(identity.fingerprint(), dir.clone()));
        // Production poll (250 ms): a 400 ms gap between handshake flights
        // must not kill the connection.
        let server = ControlServer::start_with_poll_interval(
            0,
            identity.clone(),
            shared.clone(),
            Duration::from_millis(250),
        )
        .expect("server");

        let key = rcgen::KeyPair::generate().expect("client key");
        let cert = rcgen::CertificateParams::default()
            .self_signed(&key)
            .expect("client cert");
        let client_cert_der = cert.der().as_ref().to_vec();
        shared.remember(PairedDevice {
            device_id: fingerprint(&client_cert_der),
            display_name: "Phone".into(),
            pc_fp: shared.pc_fp,
            movement_key: [0u8; 32],
            created_at_ms: 0,
        });
        let config = test_client_config(client_cert_der.clone(), key.serialize_der());
        let addr = std::net::SocketAddr::new(
            std::net::IpAddr::V4(std::net::Ipv4Addr::LOCALHOST),
            server.local_addr().port(),
        );
        let mut stream = TcpStream::connect(addr).expect("connect");
        stream
            .set_read_timeout(Some(Duration::from_secs(5)))
            .expect("timeout");
        let mut conn = rustls::ClientConnection::new(
            config,
            rustls::pki_types::ServerName::try_from("localhost").unwrap(),
        )
        .expect("client connection");
        // Drive the handshake by hand with a 400 ms pause between the
        // ClientHello flight and the Finished flight (VM scheduling jitter
        // on the lab machine is exactly this gap).
        conn.write_tls(&mut stream).expect("client hello");
        std::thread::sleep(Duration::from_millis(400));
        conn.complete_io(&mut stream).expect("handshake after gap");

        send(
            &mut conn,
            &mut stream,
            &Inbound::Resume {
                v: PROTOCOL_VERSION,
            },
        );
        match receive(&mut conn, &mut stream) {
            Outbound::ResumeResult { accepted: true, .. } => {}
            other => panic!("expected accepted resume_result, got {other:?}"),
        }

        drop(conn);
        drop(stream);
        server.stop();
        std::fs::remove_dir_all(&dir).ok();
    }

    /// Same exchange at production timings with a Phone-faithful client:
    /// 2.5 s receive timeout (the Phone's attempt-budget soTimeout),
    /// heartbeats every 2 s (first one immediate, like the Phone loop),
    /// 20 s of Session life. The GNOME lab failure had the tray showing
    /// Connected while the Phone reconnect-looped; this pins that a
    /// healthy Session stays answered for its whole life.
    #[test]
    fn session_stays_answered_at_production_timings() {
        let dir = std::env::temp_dir().join(format!("kemon-session-life-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let identity = Identity::load_or_create(&dir).expect("identity");
        let shared = Arc::new(Shared::new(identity.fingerprint(), dir.clone()));
        let server = ControlServer::start_with_poll_interval(
            0,
            identity.clone(),
            shared.clone(),
            Duration::from_millis(250),
        )
        .expect("server");

        let key = rcgen::KeyPair::generate().expect("client key");
        let cert = rcgen::CertificateParams::default()
            .self_signed(&key)
            .expect("client cert");
        let client_cert_der = cert.der().as_ref().to_vec();
        shared.remember(PairedDevice {
            device_id: fingerprint(&client_cert_der),
            display_name: "Phone".into(),
            pc_fp: shared.pc_fp,
            movement_key: [0u8; 32],
            created_at_ms: 0,
        });
        let config = test_client_config(client_cert_der.clone(), key.serialize_der());
        let addr = std::net::SocketAddr::new(
            std::net::IpAddr::V4(std::net::Ipv4Addr::LOCALHOST),
            server.local_addr().port(),
        );
        let mut stream = TcpStream::connect(addr).expect("connect");
        // The Phone's socket timeout for resume + heartbeat reads.
        stream
            .set_read_timeout(Some(Duration::from_millis(2_500)))
            .expect("timeout");
        let mut conn = rustls::ClientConnection::new(
            config,
            rustls::pki_types::ServerName::try_from("localhost").unwrap(),
        )
        .expect("client connection");
        conn.complete_io(&mut stream).expect("handshake");

        send(
            &mut conn,
            &mut stream,
            &Inbound::Resume {
                v: PROTOCOL_VERSION,
            },
        );
        match receive(&mut conn, &mut stream) {
            Outbound::ResumeResult {
                accepted: true,
                epoch: Some(_),
                ..
            } => {}
            other => panic!("expected accepted resume_result, got {other:?}"),
        }
        // The Phone's heartbeat loop sends the FIRST heartbeat immediately
        // (delay only after a success), then every 2 s -- ~20 s of Session
        // life, spanning the agent's 10 s idle timeout twice over.
        for round in 0..9 {
            if round > 0 {
                std::thread::sleep(Duration::from_millis(2_000));
            }
            send(
                &mut conn,
                &mut stream,
                &Inbound::Heartbeat {
                    v: PROTOCOL_VERSION,
                },
            );
            assert_eq!(
                receive(&mut conn, &mut stream),
                Outbound::HeartbeatResult {
                    v: PROTOCOL_VERSION
                },
                "heartbeat {round} answered",
            );
            assert!(
                shared.session.lock().unwrap().active().is_some(),
                "Session still live after heartbeat {round}"
            );
        }

        drop(conn);
        drop(stream);
        server.stop();
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn poll_timeouts_are_non_fatal_on_both_platforms_but_real_io_errors_are_fatal() {
        // Issue #13 lab regression (Fedora GNOME Wayland): a socket read
        // timeout surfaces as TimedOut on Windows but WouldBlock (EAGAIN)
        // on Linux. Both are the same poll tick and must be non-fatal --
        // the serve loop re-checks Pause/revocation/expiry/idle and keeps
        // serving the connection. A real I/O error stays fatal.
        for kind in [std::io::ErrorKind::TimedOut, std::io::ErrorKind::WouldBlock] {
            let error = std::io::Error::from(kind);
            assert_eq!(error.kind(), kind, "test fixture kind");
            assert!(is_poll_timeout(&error), "{kind:?} is a poll tick");
        }
        for kind in [
            std::io::ErrorKind::ConnectionReset,
            std::io::ErrorKind::ConnectionAborted,
            std::io::ErrorKind::BrokenPipe,
            std::io::ErrorKind::InvalidData,
        ] {
            let error = std::io::Error::from(kind);
            assert!(!is_poll_timeout(&error), "{kind:?} must stay fatal");
        }
    }

    #[test]
    fn a_live_pairing_window_outlives_a_five_second_read_timeout() {
        assert!(READ_POLL_INTERVAL < Duration::from_secs(5));
        let shared = new_shared();
        let opened = now_ms();
        shared.open_attempt(opened, nonce());
        assert!(shared.pairing_window_open(opened + 5_001));
        assert!(!shared.pairing_window_open(opened + ATTEMPT_TTL_MS));
    }

    #[test]
    fn a_silent_live_session_times_out_but_pairing_and_fresh_sessions_do_not() {
        // FR-06/§8: a held drag button must be released when the Phone
        // vanishes silently (open-but-dead TCP), not only on a clean drop.
        // The Phone heartbeats every 2 s, so the timeout spans several
        // missed heartbeats — never one slow reply.
        let token: SessionToken = 1;
        let last_seen = 100_000u128;
        assert!(!session_timed_out(Some(token), last_seen, last_seen));
        assert!(!session_timed_out(
            Some(token),
            last_seen,
            last_seen + SESSION_IDLE_TIMEOUT_MS - 1
        ));
        assert!(session_timed_out(
            Some(token),
            last_seen,
            last_seen + SESSION_IDLE_TIMEOUT_MS
        ));
        // No Session on this connection (still pairing): the two-minute
        // Pairing Attempt expiry governs, however long the human pauses.
        assert!(!session_timed_out(None, last_seen, last_seen + 10 * 60_000));
    }

    #[test]
    fn a_held_button_plus_movement_is_a_drag_at_the_injector() {
        // FR-06 acceptance (text selection / window dragging) at the agent
        // seam: button down (control channel), movement deltas (UDP), then
        // button up — the injector must see exactly that sequence.
        let shared = paired_shared();
        let injector = Arc::new(crate::injector::RecordingInjector::new());
        *shared.injector.lock().unwrap() = Some(injector.clone());
        let mut session = paired_session(b"phone cert");
        let replies = handle_message(&shared, &mut session, 1_000, &resume());
        let epoch = match &replies[..] {
            [Outbound::ResumeResult {
                epoch: Some(epoch), ..
            }] => *epoch,
            other => panic!("expected resume_result, got {other:?}"),
        };

        handle_message(&shared, &mut session, 1_001, &input(&click("left", true)));
        let datagram = movement::encrypt(
            &[0u8; 32],
            movement::Packet {
                epoch,
                seq: 1,
                dx: 10,
                dy: 0,
                scroll: 0,
            },
            &[7u8; 12],
        );
        assert!(shared.accept_movement(&datagram).is_some());
        handle_message(&shared, &mut session, 1_002, &input(&click("left", false)));

        assert_eq!(
            injector.events(),
            vec![
                InputEvent::Button {
                    button: MouseButton::Left,
                    down: true
                },
                InputEvent::MoveRelative { dx: 10, dy: 0 },
                InputEvent::Button {
                    button: MouseButton::Left,
                    down: false
                },
            ],
        );
    }

    #[test]
    fn resume_opens_a_session_without_an_open_attempt() {
        // FR-04: no Pairing Attempt is open and none is opened by resuming.
        let shared = paired_shared();
        assert!(shared.attempt.lock().unwrap().is_none());
        let mut session = paired_session(b"phone cert");

        let Outbound::ResumeResult {
            accepted: true,
            epoch: Some(epoch),
            ..
        } = handle_message(&shared, &mut session, 1_000, &resume())[0].clone()
        else {
            panic!("expected an accepted resume");
        };
        let active = shared
            .session
            .lock()
            .unwrap()
            .active()
            .cloned()
            .expect("session");
        assert_eq!(active.device_id, fingerprint(b"phone cert"));
        assert_eq!(session.token, Some(active.token));
        // FR-05: the epoch is fresh per Session, non-zero, and what the
        // Phone must stamp into every movement datagram.
        assert!(epoch > 0);
        assert_eq!(active.movement_epoch, epoch);
    }

    #[test]
    fn resume_from_an_unknown_identity_is_rejected_without_a_session() {
        let shared = paired_shared();
        let mut session = paired_session(b"stranger phone");

        assert_eq!(
            handle_message(&shared, &mut session, 1_000, &resume()),
            vec![Outbound::ResumeResult {
                v: PROTOCOL_VERSION,
                accepted: false,
                reason: Some("not-paired".into()),
                epoch: None,
            }],
        );
        assert!(shared.session.lock().unwrap().active().is_none());
        assert_eq!(session.token, None);
    }

    #[test]
    fn input_outside_a_session_is_rejected_even_while_paired() {
        let shared = paired_shared();
        let mut session = paired_session(b"phone cert");

        assert_eq!(
            handle_message(&shared, &mut session, 1_000, &input("click")),
            error("no-session"),
        );
        assert_eq!(*shared.injector_calls.lock().unwrap(), 0);
    }

    #[test]
    fn input_after_resume_reaches_the_injector() {
        let shared = paired_shared();
        let mut session = paired_session(b"phone cert");

        handle_message(&shared, &mut session, 1_000, &resume());
        assert_eq!(
            handle_message(&shared, &mut session, 1_000, &input(&click("left", true))),
            Vec::<Outbound>::new(),
        );
        assert_eq!(*shared.injector_calls.lock().unwrap(), 1);
    }

    #[test]
    fn a_bad_input_payload_is_rejected() {
        let shared = paired_shared();
        let mut session = paired_session(b"phone cert");
        handle_message(&shared, &mut session, 1_000, &resume());

        assert_eq!(
            handle_message(&shared, &mut session, 1_000, &input("click")),
            error("bad-input"),
        );
        assert_eq!(*shared.injector_calls.lock().unwrap(), 0);
    }

    #[test]
    fn clicks_press_and_release_through_the_injector_within_the_session() {
        let shared = paired_shared();
        let injector = Arc::new(crate::injector::RecordingInjector::new());
        *shared.injector.lock().unwrap() = Some(injector.clone());
        let mut session = paired_session(b"phone cert");
        handle_message(&shared, &mut session, 1_000, &resume());
        let token = session.token.expect("session token");

        handle_message(&shared, &mut session, 1_000, &input(&click("left", true)));
        handle_message(&shared, &mut session, 1_001, &input(&click("right", true)));
        handle_message(&shared, &mut session, 1_002, &input(&click("left", false)));
        assert_eq!(
            injector.events(),
            vec![
                InputEvent::Button {
                    button: MouseButton::Left,
                    down: true
                },
                InputEvent::Button {
                    button: MouseButton::Right,
                    down: true
                },
                InputEvent::Button {
                    button: MouseButton::Left,
                    down: false
                },
            ],
        );
        // Left was released, right is still held inside the Session.
        let session = shared.session.lock().unwrap();
        let active = session.active().unwrap();
        assert!(!active.held.is_held(MouseButton::Left.id()));
        assert!(active.held.is_held(MouseButton::Right.id()));
        drop(active);
        drop(session);
        let _ = token;
    }

    #[test]
    fn committed_text_reaches_the_injector_as_unicode_text() {
        // FR-07 acceptance at the agent seam: text sent by a Paired Device
        // inside its Session (accented letters, symbols, emoji) reaches the
        // injector verbatim.
        let shared = paired_shared();
        let injector = Arc::new(crate::injector::RecordingInjector::new());
        *shared.injector.lock().unwrap() = Some(injector.clone());
        let mut session = paired_session(b"phone cert");
        handle_message(&shared, &mut session, 1_000, &resume());

        handle_message(
            &shared,
            &mut session,
            1_000,
            &input(&text_payload("café 😀! 42", 0)),
        );
        handle_message(&shared, &mut session, 1_001, &input(&text_payload("u", 1)));
        // deleteBefore is required on the wire: omitting it is a bad payload.
        assert_eq!(
            handle_message(
                &shared,
                &mut session,
                1_002,
                &input(r#"{"kind":"text","text":"é"}"#),
            ),
            error("bad-input"),
        );

        assert_eq!(
            injector.events(),
            vec![
                InputEvent::Text {
                    text: "café 😀! 42".into(),
                    delete_before: 0
                },
                InputEvent::Text {
                    text: "u".into(),
                    delete_before: 1
                },
            ],
        );
        assert_eq!(*shared.injector_calls.lock().unwrap(), 2);
    }

    /// FR-08: a special-key payload as the Phone sends it.
    fn key_payload(wire_name: &str, down: bool) -> String {
        serde_json::to_string(&InputPayload::Key {
            key: KeyCodeWire::from_wire_name(wire_name).expect("known FR-08/FR-09 key"),
            down,
        })
        .unwrap()
    }

    #[test]
    fn every_fr09_modifier_reaches_the_injector_as_a_modifier_key_code() {
        use crate::injector::Modifier;

        let shared = paired_shared();
        let injector = Arc::new(crate::injector::RecordingInjector::new());
        *shared.injector.lock().unwrap() = Some(injector.clone());
        let mut session = paired_session(b"phone cert");
        handle_message(&shared, &mut session, 1_000, &resume());

        // Wire names from docs/protocol/pairing.md, an independent source of
        // truth for the mapping under test.
        let modifiers = [
            ("ctrl", Modifier::Ctrl),
            ("alt", Modifier::Alt),
            ("shift", Modifier::Shift),
            ("win", Modifier::Win),
        ];
        for (name, modifier) in modifiers {
            handle_message(
                &shared,
                &mut session,
                1_000,
                &input(&key_payload(name, true)),
            );
            handle_message(
                &shared,
                &mut session,
                1_001,
                &input(&key_payload(name, false)),
            );
        }

        let mut want = Vec::new();
        for (_, modifier) in modifiers {
            want.push(InputEvent::Modifier {
                modifier,
                down: true,
            });
            want.push(InputEvent::Modifier {
                modifier,
                down: false,
            });
        }
        assert_eq!(injector.events(), want);
        assert_eq!(*shared.injector_calls.lock().unwrap(), 8);
        // Every press was released inside the Session: nothing stays held.
        assert!(shared
            .session
            .lock()
            .unwrap()
            .active()
            .unwrap()
            .held
            .is_empty());
    }

    #[test]
    fn fr09_letter_key_codes_reach_the_injector_as_letter_key_presses() {
        let shared = paired_shared();
        let injector = Arc::new(crate::injector::RecordingInjector::new());
        *shared.injector.lock().unwrap() = Some(injector.clone());
        let mut session = paired_session(b"phone cert");
        handle_message(&shared, &mut session, 1_000, &resume());

        // Ctrl+C, Win+D and Ctrl+Alt+T ride the wire as modifier and letter
        // key codes (docs/protocol/pairing.md, "Modifiers and letters (FR-09)").
        for name in ["ctrl", "c", "d", "t", "win", "alt"] {
            handle_message(
                &shared,
                &mut session,
                1_000,
                &input(&key_payload(name, true)),
            );
            handle_message(
                &shared,
                &mut session,
                1_001,
                &input(&key_payload(name, false)),
            );
        }

        let mut letters = Vec::new();
        let mut modifiers = Vec::new();
        for event in injector.events() {
            match event {
                InputEvent::Modifier { modifier, down } if down => modifiers.push(modifier),
                InputEvent::Letter { letter, down } if down => letters.push(letter.as_char()),
                _ => {}
            }
        }
        assert_eq!(letters, vec!['c', 'd', 't']);
        assert_eq!(
            modifiers,
            vec![
                crate::injector::Modifier::Ctrl,
                crate::injector::Modifier::Win,
                crate::injector::Modifier::Alt
            ],
        );
        assert!(shared
            .session
            .lock()
            .unwrap()
            .active()
            .unwrap()
            .held
            .is_empty());
    }

    #[test]
    fn held_modifiers_and_letters_are_released_when_the_session_ends() {
        use crate::injector::{Letter, Modifier};

        // FR-09 acceptance shape: Ctrl held, then C pressed — the injector
        // sees a genuine Ctrl+C — and the connection drops before the Phone
        // released anything: §8 releases all of it (never restored).
        let shared = paired_shared();
        let injector = Arc::new(crate::injector::RecordingInjector::new());
        *shared.injector.lock().unwrap() = Some(injector.clone());
        let mut session = paired_session(b"phone cert");
        handle_message(&shared, &mut session, 1_000, &resume());
        handle_message(
            &shared,
            &mut session,
            1_000,
            &input(&key_payload("ctrl", true)),
        );
        handle_message(
            &shared,
            &mut session,
            1_001,
            &input(&key_payload("c", true)),
        );

        shared.session_end(session.token.expect("session token"));

        // §8 releases every held input in held-id order (Ctrl = 29 sorts
        // before the letter c = 35): both releases land, none is restored.
        let ctrl = Modifier::Ctrl;
        let c = Letter::from_char('c').expect("letter key");
        assert_eq!(
            injector.events(),
            vec![
                InputEvent::Modifier {
                    modifier: ctrl,
                    down: true
                },
                InputEvent::Letter {
                    letter: c,
                    down: true
                },
                InputEvent::Modifier {
                    modifier: ctrl,
                    down: false
                },
                InputEvent::Letter {
                    letter: c,
                    down: false
                },
            ],
        );
        assert!(shared.session.lock().unwrap().active().is_none());
    }

    #[test]
    fn every_fr08_special_key_reaches_the_injector_as_a_key_code() {
        use crate::injector::SpecialKey;

        let shared = paired_shared();
        let injector = Arc::new(crate::injector::RecordingInjector::new());
        *shared.injector.lock().unwrap() = Some(injector.clone());
        let mut session = paired_session(b"phone cert");
        handle_message(&shared, &mut session, 1_000, &resume());

        let wire_names = [
            "escape",
            "tab",
            "enter",
            "backspace",
            "delete",
            "home",
            "end",
            "pageUp",
            "pageDown",
            "arrowUp",
            "arrowDown",
            "arrowLeft",
            "arrowRight",
        ];
        let expected = [
            SpecialKey::Escape,
            SpecialKey::Tab,
            SpecialKey::Enter,
            SpecialKey::Backspace,
            SpecialKey::Delete,
            SpecialKey::Home,
            SpecialKey::End,
            SpecialKey::PageUp,
            SpecialKey::PageDown,
            SpecialKey::ArrowUp,
            SpecialKey::ArrowDown,
            SpecialKey::ArrowLeft,
            SpecialKey::ArrowRight,
        ];
        for name in wire_names {
            handle_message(
                &shared,
                &mut session,
                1_000,
                &input(&key_payload(name, true)),
            );
            handle_message(
                &shared,
                &mut session,
                1_001,
                &input(&key_payload(name, false)),
            );
        }

        let mut want = Vec::new();
        for key in expected {
            want.push(InputEvent::Key { key, down: true });
            want.push(InputEvent::Key { key, down: false });
        }
        assert_eq!(injector.events(), want);
        assert_eq!(*shared.injector_calls.lock().unwrap(), 26);
        // Every press was released inside the Session: nothing stays held.
        assert!(shared
            .session
            .lock()
            .unwrap()
            .active()
            .unwrap()
            .held
            .is_empty());
    }

    #[test]
    fn an_unknown_key_code_is_a_bad_input() {
        // F1-F12 are 1.1 (FR-13); until then an unknown key code never
        // reaches the injector.
        let shared = paired_shared();
        let injector = Arc::new(crate::injector::RecordingInjector::new());
        *shared.injector.lock().unwrap() = Some(injector.clone());
        let mut session = paired_session(b"phone cert");
        handle_message(&shared, &mut session, 1_000, &resume());

        // Not a key code: the FR-09 name space is FR-08 names, the four
        // modifier names and one lowercase ASCII letter — nothing else.
        for name in ["f1", "ctrl-c", "C", "é", "!", "", "a b"] {
            assert_eq!(
                handle_message(
                    &shared,
                    &mut session,
                    1_000,
                    &input(&format!(r#"{{"kind":"key","key":{name:?},"down":true}}"#)),
                ),
                error("bad-input"),
                "{name:?} must be a bad input",
            );
        }
        assert!(injector.events().is_empty());
    }

    #[test]
    fn a_special_key_outside_a_session_never_reaches_the_injector() {
        let shared = paired_shared();
        let injector = Arc::new(crate::injector::RecordingInjector::new());
        *shared.injector.lock().unwrap() = Some(injector.clone());
        let mut session = paired_session(b"phone cert");

        assert_eq!(
            handle_message(
                &shared,
                &mut session,
                1_000,
                &input(&key_payload("escape", true))
            ),
            error("no-session"),
        );
        assert!(injector.events().is_empty());
    }

    #[test]
    fn ending_the_session_releases_a_held_special_key() {
        use crate::injector::SpecialKey;

        let shared = paired_shared();
        let injector = Arc::new(crate::injector::RecordingInjector::new());
        *shared.injector.lock().unwrap() = Some(injector.clone());
        let mut session = paired_session(b"phone cert");
        handle_message(&shared, &mut session, 1_000, &resume());
        handle_message(
            &shared,
            &mut session,
            1_000,
            &input(&key_payload("arrowLeft", true)),
        );

        // Connection loss (SPEC section 8): the held key is released through
        // the injector, and a new Session would start with nothing held.
        shared.session_end(session.token.expect("session token"));
        assert_eq!(
            injector.events(),
            vec![
                InputEvent::Key {
                    key: SpecialKey::ArrowLeft,
                    down: true
                },
                InputEvent::Key {
                    key: SpecialKey::ArrowLeft,
                    down: false
                },
            ],
        );
    }

    #[test]
    fn text_outside_a_session_never_reaches_the_injector() {
        let shared = paired_shared();
        let injector = Arc::new(crate::injector::RecordingInjector::new());
        *shared.injector.lock().unwrap() = Some(injector.clone());
        let mut session = paired_session(b"phone cert");

        assert_eq!(
            handle_message(&shared, &mut session, 1_000, &input(&text_payload("hi", 0))),
            error("no-session"),
        );
        assert!(injector.events().is_empty());
    }

    #[test]
    fn an_empty_text_edit_injects_nothing() {
        let shared = paired_shared();
        let injector = Arc::new(crate::injector::RecordingInjector::new());
        *shared.injector.lock().unwrap() = Some(injector.clone());
        let mut session = paired_session(b"phone cert");
        handle_message(&shared, &mut session, 1_000, &resume());

        assert_eq!(
            handle_message(&shared, &mut session, 1_000, &input(&text_payload("", 0))),
            Vec::<Outbound>::new(),
        );
        assert!(injector.events().is_empty());
        assert_eq!(*shared.injector_calls.lock().unwrap(), 0);
    }

    #[test]
    fn ending_the_connection_releases_held_buttons_through_the_injector() {
        let shared = paired_shared();
        let injector = Arc::new(crate::injector::RecordingInjector::new());
        *shared.injector.lock().unwrap() = Some(injector.clone());
        let mut session = paired_session(b"phone cert");
        handle_message(&shared, &mut session, 1_000, &resume());
        handle_message(&shared, &mut session, 1_000, &input(&click("left", true)));

        // The connection drops (SessionDropGuard path): held buttons are
        // released, not held forever (SPEC section 8).
        shared.session_end(session.token.expect("session token"));
        assert_eq!(
            injector.events(),
            vec![
                InputEvent::Button {
                    button: MouseButton::Left,
                    down: true
                },
                InputEvent::Button {
                    button: MouseButton::Left,
                    down: false
                },
            ],
        );
    }

    #[test]
    fn a_new_session_preempts_the_running_one() {
        let shared = paired_shared();
        let other_fp = fingerprint(b"other phone");
        shared.remember(PairedDevice {
            device_id: other_fp,
            display_name: "Other Phone".into(),
            pc_fp: shared.pc_fp,
            movement_key: [0u8; 32],
            created_at_ms: 0,
        });

        let mut session_a = paired_session(b"phone cert");
        handle_message(&shared, &mut session_a, 1_000, &resume());
        let token_a = session_a.token.expect("session a token");

        // Hold an input inside A's Session, then let B reconnect (preempt).
        shared.session.lock().unwrap().hold(token_a, 7);
        let mut session_b = paired_session(b"other phone");
        let Outbound::ResumeResult { accepted: true, .. } =
            handle_message(&shared, &mut session_b, 2_000, &resume())[0].clone()
        else {
            panic!("expected an accepted resume");
        };

        // A's held input was released and A's further traffic is rejected.
        let active = shared
            .session
            .lock()
            .unwrap()
            .active()
            .cloned()
            .expect("session");
        assert_eq!(active.device_id, other_fp);
        assert!(active.held.is_empty());
        assert_eq!(
            handle_message(&shared, &mut session_a, 2_000, &input("x")),
            error("no-session"),
        );
        // Issue #24: A's heartbeat names the preemption so A suppresses
        // auto-reconnect instead of stealing the Session back.
        assert_eq!(
            handle_message(&shared, &mut session_a, 2_000, &heartbeat()),
            error("preempted"),
        );
        assert_eq!(
            handle_message(&shared, &mut session_b, 2_000, &heartbeat()),
            vec![Outbound::HeartbeatResult {
                v: PROTOCOL_VERSION
            }],
        );
    }

    #[test]
    fn ending_the_preempted_connection_leaves_the_running_session_alive() {
        let shared = paired_shared();
        let mut session_a = paired_session(b"phone cert");
        handle_message(&shared, &mut session_a, 1_000, &resume());
        let token_a = session_a.token.expect("session a token");

        // The same Phone reconnects (e.g. after a Wi-Fi drop) and preempts.
        let mut session_b = paired_session(b"phone cert");
        handle_message(&shared, &mut session_b, 2_000, &resume());
        let token_b = session_b.token.expect("session b token");

        // A's connection notices its loss and ends — but it was preempted,
        // so B's Session must survive (ADR-0004).
        shared.session_end(token_a);
        assert!(shared.session_is_active(token_b));
        assert_eq!(
            handle_message(&shared, &mut session_b, 2_000, &input(&click("left", true))),
            Vec::<Outbound>::new(),
        );
    }

    #[test]
    fn revocation_ends_the_session_and_releases_held_input() {
        let shared = paired_shared();
        let mut session = paired_session(b"phone cert");
        handle_message(&shared, &mut session, 1_000, &resume());
        let token = session.token.expect("session token");
        shared.session.lock().unwrap().hold(token, 7);

        shared.revoke();

        assert!(shared.session.lock().unwrap().active().is_none());
        assert!(shared.paired.lock().unwrap().is_empty());
        assert_eq!(
            handle_message(&shared, &mut session, 2_000, &input("click")),
            error("unpaired"),
        );
    }

    #[test]
    fn a_phone_revokes_itself_and_its_session_ends_immediately() {
        // FR-11: a Phone-initiated `revoke` deletes its Paired Device on
        // the PC and ends its Session, releasing held input — the same
        // effect as a PC-side revocation, from the other side.
        use crate::injector::{InputEvent, RecordingInjector};

        let shared = paired_shared();
        let injector = Arc::new(RecordingInjector::new());
        *shared.injector.lock().unwrap() = Some(injector.clone() as Arc<_>);
        let mut session = paired_session(b"phone cert");
        handle_message(&shared, &mut session, 1_000, &resume());
        let token = session.token.expect("session token");
        shared
            .session
            .lock()
            .unwrap()
            .hold(token, crate::injector::MouseButton::Left.id());

        let replies = handle_message(&shared, &mut session, 1_001, &revoke_msg());

        assert_eq!(
            replies,
            vec![Outbound::RevokeResult {
                v: PROTOCOL_VERSION,
                reason: None
            }],
        );
        assert!(!shared.is_paired(&fingerprint(b"phone cert")));
        assert!(shared.session.lock().unwrap().active().is_none());
        assert!(
            injector.events().contains(&InputEvent::Button {
                button: crate::injector::MouseButton::Left,
                down: false,
            }),
            "held input released on Phone-initiated revocation: {:?}",
            injector.events(),
        );
        // Further input from the revoked Phone is rejected, but it is not
        // banned: the same identity may pair again later (fresh attempt).
        assert_eq!(
            handle_message(&shared, &mut session, 1_002, &input(&click("left", true))),
            error("unpaired"),
        );
        assert_eq!(
            handle_message(&shared, &mut session, 1_002, &resume()),
            vec![Outbound::ResumeResult {
                v: PROTOCOL_VERSION,
                accepted: false,
                reason: Some("not-paired".into()),
                epoch: None,
            }],
        );
    }

    #[test]
    fn a_phone_cannot_revoke_another_paired_device() {
        // FR-11: `revoke` is authenticated by the TLS peer certificate, so
        // one Phone can only remove its own entry — never another's.
        let shared = paired_shared();
        let other_fp = fingerprint(b"other phone");
        shared.remember(PairedDevice {
            device_id: other_fp,
            display_name: "Other Phone".into(),
            pc_fp: shared.pc_fp,
            movement_key: [0u8; 32],
            created_at_ms: 0,
        });
        let mut session = paired_session(b"phone cert");

        let replies = handle_message(&shared, &mut session, 1_000, &revoke_msg());

        assert_eq!(
            replies,
            vec![Outbound::RevokeResult {
                v: PROTOCOL_VERSION,
                reason: None
            }],
        );
        assert!(!shared.is_paired(&fingerprint(b"phone cert")));
        assert!(
            shared.is_paired(&other_fp),
            "the other Paired Device survives"
        );
    }

    #[test]
    fn revoke_from_an_unpaired_identity_is_not_paired_and_removes_nothing() {
        let shared = paired_shared();
        let mut session = paired_session(b"stranger phone");

        assert_eq!(
            handle_message(&shared, &mut session, 1_000, &revoke_msg()),
            vec![Outbound::RevokeResult {
                v: PROTOCOL_VERSION,
                reason: Some("not-paired".into()),
            }],
        );
        assert!(shared.is_paired(&fingerprint(b"phone cert")));
    }

    #[test]
    fn revoking_one_device_does_not_end_another_devices_session() {
        // FR-11/ADR-0004: with one live Session at a time, revoking a stale
        // entry from the PC leaves the other Phone's Session running.
        let shared = paired_shared();
        let other_fp = fingerprint(b"other phone");
        shared.remember(PairedDevice {
            device_id: other_fp,
            display_name: "Other Phone".into(),
            pc_fp: shared.pc_fp,
            movement_key: [0u8; 32],
            created_at_ms: 0,
        });
        let mut session_b = paired_session(b"other phone");
        handle_message(&shared, &mut session_b, 1_000, &resume());
        let token_b = session_b.token.expect("session b token");

        assert!(shared.revoke_device(&fingerprint(b"phone cert")));

        assert!(!shared.is_paired(&fingerprint(b"phone cert")));
        assert!(shared.session_is_active(token_b));
        assert_eq!(
            handle_message(&shared, &mut session_b, 1_001, &input(&click("left", true))),
            Vec::<Outbound>::new(),
        );
    }

    #[test]
    fn a_revoked_devices_live_session_is_dropped_and_held_input_released() {
        // FR-11 acceptance: revocation immediately drops the active
        // connection's Session (held input released) — not at TCP close.
        use crate::injector::{InputEvent, RecordingInjector};

        let shared = paired_shared();
        let injector = Arc::new(RecordingInjector::new());
        *shared.injector.lock().unwrap() = Some(injector.clone() as Arc<_>);
        let mut session = paired_session(b"phone cert");
        handle_message(&shared, &mut session, 1_000, &resume());
        let token = session.token.expect("session token");
        shared
            .session
            .lock()
            .unwrap()
            .hold(token, crate::injector::MouseButton::Left.id());

        assert!(shared.revoke_device(&fingerprint(b"phone cert")));

        assert!(shared.session.lock().unwrap().active().is_none());
        assert!(
            injector.events().contains(&InputEvent::Button {
                button: crate::injector::MouseButton::Left,
                down: false,
            }),
            "held input released on revocation: {:?}",
            injector.events(),
        );
        // The still-open connection now sends input into nothing.
        assert_eq!(
            handle_message(&shared, &mut session, 1_001, &input(&click("left", true))),
            error("unpaired"),
        );
        assert_eq!(*shared.injector_calls.lock().unwrap(), 0);
    }

    #[test]
    fn rename_changes_only_the_display_name_of_the_named_identity() {
        // FR-11: Display Name is cosmetic and independently renameable;
        // identity, keys and the other same-named entry are untouched.
        let shared = paired_shared();
        let other_fp = fingerprint(b"other phone");
        shared.remember(PairedDevice {
            device_id: other_fp,
            display_name: "Phone".into(),
            pc_fp: shared.pc_fp,
            movement_key: [9u8; 32],
            created_at_ms: 5,
        });

        let renamed = shared
            .rename_device(&fingerprint(b"phone cert"), "Living Room Phone")
            .expect("renamed");

        assert_eq!(renamed.display_name, "Living Room Phone");
        assert_eq!(renamed.device_id, fingerprint(b"phone cert"));
        let paired = shared.paired.lock().unwrap().clone();
        assert_eq!(paired.len(), 2);
        assert_eq!(paired[0].display_name, "Living Room Phone");
        assert_eq!(paired[1].display_name, "Phone");
        assert_eq!(paired[1].movement_key, [9u8; 32]);
        // Unknown identity: nothing renamed, nothing created.
        assert!(shared.rename_device(&fingerprint(b"ghost"), "X").is_none());
        assert_eq!(shared.paired.lock().unwrap().len(), 2);
    }

    #[test]
    fn a_reinstalled_phone_gets_a_second_entry_even_with_the_same_name() {
        // FR-11/§6.8: identity decides; a fresh cert fingerprint is a new
        // Paired Device even when the Display Name is identical, and the
        // stale entry is never silently replaced by name.
        let shared = new_shared();
        let old_fp = fingerprint(b"phone cert before reset");
        let new_fp = fingerprint(b"phone cert after reset");
        shared.remember(PairedDevice {
            device_id: old_fp,
            display_name: "Pixel 8".into(),
            pc_fp: shared.pc_fp,
            movement_key: [1u8; 32],
            created_at_ms: 0,
        });
        shared.remember(PairedDevice {
            device_id: new_fp,
            display_name: "Pixel 8".into(),
            pc_fp: shared.pc_fp,
            movement_key: [2u8; 32],
            created_at_ms: 1,
        });

        let paired = shared.paired.lock().unwrap().clone();
        assert_eq!(paired.len(), 2, "both entries coexist");
        assert!(paired.iter().all(|d| d.display_name == "Pixel 8"));
        assert!(shared.is_paired(&old_fp));
        assert!(shared.is_paired(&new_fp));
    }

    #[test]
    fn heartbeat_only_within_the_open_session() {
        let shared = paired_shared();
        let mut session = paired_session(b"phone cert");

        assert_eq!(
            handle_message(&shared, &mut session, 1_000, &heartbeat()),
            error("no-session"),
        );
        handle_message(&shared, &mut session, 1_000, &resume());
        assert_eq!(
            handle_message(&shared, &mut session, 1_000, &heartbeat()),
            vec![Outbound::HeartbeatResult {
                v: PROTOCOL_VERSION
            }],
        );
        assert_eq!(*shared.injector_calls.lock().unwrap(), 0);
    }

    #[test]
    fn a_revoked_phones_heartbeat_is_not_paired_and_never_reopens_a_session() {
        // Issue #24 (review fix 2): revocation while connected ends the
        // live Session; the next heartbeat refuses as `not-paired` (the
        // same reason as the offline resume refusal), so the Phone removes
        // its entry. Answering with an accepted Session here would be a
        // probe resume stealing authority — never do that.
        let shared = paired_shared();
        let mut session = paired_session(b"phone cert");
        handle_message(&shared, &mut session, 1_000, &resume());
        assert!(session.token.is_some());

        assert!(shared.revoke_device(&fingerprint(b"phone cert")));
        assert_eq!(
            handle_message(&shared, &mut session, 1_001, &heartbeat()),
            error("not-paired"),
        );
        assert!(shared.session.lock().unwrap().active().is_none());
    }

    #[test]
    fn a_preempted_phones_heartbeat_is_preempted_and_never_reopens_a_session() {
        // Issue #24 (review fix 1, AC3): Phone B preempts Phone A. A's next
        // heartbeat is `preempted` — A stays Paired, suppresses, and its
        // heartbeat must not reopen a Session (which would steal it back).
        let shared = paired_shared();
        let other_fp = fingerprint(b"other phone");
        shared.remember(PairedDevice {
            device_id: other_fp,
            display_name: "Other Phone".into(),
            pc_fp: shared.pc_fp,
            movement_key: [0u8; 32],
            created_at_ms: 0,
        });

        let mut session_a = paired_session(b"phone cert");
        handle_message(&shared, &mut session_a, 1_000, &resume());
        let mut session_b = paired_session(b"other phone");
        handle_message(&shared, &mut session_b, 2_000, &resume());

        assert_eq!(
            handle_message(&shared, &mut session_a, 2_001, &heartbeat()),
            error("preempted"),
        );
        // B's Session is untouched by A's heartbeat.
        let active = shared
            .session
            .lock()
            .unwrap()
            .active()
            .cloned()
            .expect("session");
        assert_eq!(active.device_id, other_fp);
        // Issue #24: the preemption predicate the serving loop pushes on —
        // A's old token lost to a DIFFERENT device; B's token did not.
        let token_a = session_a.token.expect("session a token");
        let token_b = session_b.token.expect("session b token");
        assert!(shared.session_preempted_by_other(token_a, &fingerprint(b"phone cert")));
        assert!(!shared.session_preempted_by_other(token_b, &other_fp));
    }
}
