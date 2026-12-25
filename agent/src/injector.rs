//! FR-05 input injection seam: the platform-neutral last step after a control
//! or movement event has been accepted from a Paired Device (SPEC section 7).
//!
//! Windows uses `SendInput` at user level (ADR-0002). Linux (FR-12) reuses
//! this same seam: XTest on X11, the RemoteDesktop portal + EIS on Wayland,
//! with `uinput` as the documented opt-in fallback (ADR-0003). The backend
//! choice lives in [`crate::injector::linux`]. Held inputs are tracked in
//! [`crate::session`] as `u32` ids so that losing a Session can release them.

/// A mouse button. The discriminant doubles as the [`crate::session`]
/// held-input id, so it must be stable and non-zero (`0` is "no session").
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum MouseButton {
    Left = 1,
    Right = 2,
}

impl MouseButton {
    pub fn id(self) -> u32 {
        self as u32
    }

    /// The button a released held-input id refers to, if any.
    pub fn from_id(id: u32) -> Option<Self> {
        match id {
            1 => Some(MouseButton::Left),
            2 => Some(MouseButton::Right),
            _ => None,
        }
    }
}

/// FR-08: a special key, identified by its logical key code — never by a
/// layout-dependent character — so every platform maps the same code to
/// its own key (Windows VK, X11 keysym, ...; SPEC section 5). The
/// discriminant doubles as the [`crate::session`] held-input id, so the
/// values are stable, non-zero and distinct from the mouse-button ids
/// (1 and 2). The F1-F12 function row is 1.1 (FR-13).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum SpecialKey {
    Escape = 16,
    Tab = 17,
    Enter = 18,
    Backspace = 19,
    Delete = 20,
    Home = 21,
    End = 22,
    PageUp = 23,
    PageDown = 24,
    ArrowUp = 25,
    ArrowDown = 26,
    ArrowLeft = 27,
    ArrowRight = 28,
}

impl SpecialKey {
    pub fn id(self) -> u32 {
        self as u32
    }

    /// The key a released held-input id refers to, if any.
    pub fn from_id(id: u32) -> Option<Self> {
        match id {
            16 => Some(SpecialKey::Escape),
            17 => Some(SpecialKey::Tab),
            18 => Some(SpecialKey::Enter),
            19 => Some(SpecialKey::Backspace),
            20 => Some(SpecialKey::Delete),
            21 => Some(SpecialKey::Home),
            22 => Some(SpecialKey::End),
            23 => Some(SpecialKey::PageUp),
            24 => Some(SpecialKey::PageDown),
            25 => Some(SpecialKey::ArrowUp),
            26 => Some(SpecialKey::ArrowDown),
            27 => Some(SpecialKey::ArrowLeft),
            28 => Some(SpecialKey::ArrowRight),
            _ => None,
        }
    }

    /// Every FR-08 special key, in requirement order.
    pub const ALL: [Self; 13] = [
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
}

/// FR-09: a modifier key (Ctrl, Alt, Shift, Win/Super), identified by its
/// logical key code like a [`SpecialKey`] so the PC keyboard layout cannot
/// alter it (SPEC section 5). A held modifier is tracked inside the Session
/// exactly like a key or button, so losing the connection releases it
/// (SPEC section 8). The discriminant doubles as the held-input id: stable,
/// non-zero, and distinct from mouse buttons (1-2) and special keys (16-28).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Modifier {
    Ctrl = 29,
    Alt = 30,
    Shift = 31,
    Win = 32,
}

impl Modifier {
    pub fn id(self) -> u32 {
        self as u32
    }

    /// The modifier a released held-input id refers to, if any.
    pub fn from_id(id: u32) -> Option<Self> {
        match id {
            29 => Some(Modifier::Ctrl),
            30 => Some(Modifier::Alt),
            31 => Some(Modifier::Shift),
            32 => Some(Modifier::Win),
            _ => None,
        }
    }

    /// Every FR-09 modifier, in requirement order.
    pub const ALL: [Self; 4] = [
        Modifier::Ctrl,
        Modifier::Alt,
        Modifier::Shift,
        Modifier::Win,
    ];
}

/// FR-09: one ASCII letter key (`a`-`z`) — the second half of a key
/// combination such as Ctrl+C or Win+D. Letters ride the wire as key codes,
/// never as text: a real key press is what combines with the held modifier
/// on the PC, while FR-07 Unicode text would type beside it instead.
/// Committed letters reach the PC as [`InputEvent::Text`] unless a
/// modifier is active (see docs/protocol/pairing.md, "Modifiers and letters (FR-09)").
///
/// The id space (`33`-`58`) is the held-input namespace shared with buttons
/// (1-2), special keys (16-28) and modifiers (29-32): a press is tracked
/// inside the Session and released on loss like every other key.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct Letter(char);

impl Letter {
    /// The letter key for `c`, if it is one (`a`-`z`, lowercase only — the
    /// wire names are lowercase and case carries no VK distinction).
    pub fn from_char(c: char) -> Option<Self> {
        c.is_ascii_lowercase().then_some(Self(c))
    }

    pub fn as_char(self) -> char {
        self.0
    }

    pub fn id(self) -> u32 {
        LETTER_ID_BASE + u32::from(self.0 as u8 - b'a')
    }

    /// The letter key a released held-input id refers to, if any.
    pub fn from_id(id: u32) -> Option<Self> {
        let offset = id.checked_sub(LETTER_ID_BASE)?;
        (offset < 26).then_some(Self((b'a' + offset as u8) as char))
    }
}

/// First held-input id of the FR-09 letter keys (`a` = 33, ..., `z` = 58).
const LETTER_ID_BASE: u32 = 33;

/// Wheel-unit scale: one notch (one classic wheel click) is 120 units --
/// the Phone (`docs/protocol/pairing.md`, "Scroll units and inversion"),
/// SendInput, XTest and EI all speak this unit.
pub const WHEEL_DELTA: i64 = 120;

/// Accumulates sub-notch scroll remainders across events so a stream of
/// fractional wheel units becomes whole notches without losing the
/// fraction (toward-zero truncation keeps the remainder's sign, so a
/// direction change cancels rather than latching stale scroll).
///
/// The Phone emits wheel units continuously: two-finger travel becomes
/// 120 units per 48 px, so a normal scroll gesture sends many events of
/// a few units each (2.5 units/px). Backends that only accept whole
/// notches (XTest button 4/5, uinput `REL_WHEEL`, EI `scroll_discrete`
/// on compositors that divide by 120) must therefore carry the
/// remainder across events -- truncating each event to `dy / 120`
/// silently drops nearly all scroll travel (the issue #13 GNOME
/// Wayland and X11 lab failures). Windows never hits this: `SendInput`
/// carries the fractions in `mouseData` and the OS accumulates per app.
/// Pure, so the rule is unit-tested without a compositor.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct ScrollAccumulator {
    remainder: i64,
}

impl ScrollAccumulator {
    /// Fold one event's wheel units in; returns the whole-notch steps to
    /// emit now (in our sign convention: positive = scroll up), with any
    /// sub-notch remainder retained for the next event.
    pub fn push(&mut self, dy: i64) -> i64 {
        self.remainder = self.remainder.saturating_add(dy);
        let notches = self.remainder / WHEEL_DELTA;
        self.remainder -= notches * WHEEL_DELTA;
        notches
    }

    /// The still-unemitted sub-notch remainder (tests/diagnostics).
    pub fn remainder(&self) -> i64 {
        self.remainder
    }
}

/// One accepted input event, ready for injection.
#[derive(Clone, PartialEq, Eq)]
pub enum InputEvent {
    /// Relative cursor movement in pixels; may be combined with scroll.
    MoveRelative { dx: i32, dy: i32 },
    /// Mouse button press or release; a release also ends a held state.
    Button { button: MouseButton, down: bool },
    /// Vertical scroll in wheel units (one notch is 120, positive scrolls up).
    Scroll { dy: i32 },
    /// FR-07: committed keyboard text as Unicode characters (never host
    /// keycodes, so the PC layout cannot alter it), preceded by
    /// `delete_before` Backspace presses replaying a local deletion.
    /// The text is never logged or stored (SPEC section 12).
    Text { text: String, delete_before: u32 },
    /// FR-08: a special-key press or release by logical key code. A held
    /// key is tracked inside the Session and released on Session end.
    Key { key: SpecialKey, down: bool },
    /// FR-09: a modifier press or release (Ctrl, Alt, Shift, Win/Super),
    /// by logical key code like a special key. Held inside the Session and
    /// released on Session end, preemption or revocation (SPEC section 8);
    /// combinations emerge from the OS key state, in arrival order.
    Modifier { modifier: Modifier, down: bool },
    /// FR-09: one ASCII letter key press or release (`a`-`z`), the partner
    /// of a combination such as Ctrl+C. Sent as a key code — never as
    /// FR-07 text — so it combines with whatever modifiers the Session
    /// holds down. Also tracked and released on Session end.
    Letter { letter: Letter, down: bool },
}

impl std::fmt::Debug for InputEvent {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            InputEvent::MoveRelative { dx, dy } => f
                .debug_struct("MoveRelative")
                .field("dx", dx)
                .field("dy", dy)
                .finish(),
            InputEvent::Button { button, down } => f
                .debug_struct("Button")
                .field("button", button)
                .field("down", down)
                .finish(),
            InputEvent::Scroll { dy } => f.debug_struct("Scroll").field("dy", dy).finish(),
            // Typed text must never reach a log line, even via `{:?}`.
            InputEvent::Text { delete_before, .. } => f
                .debug_struct("Text")
                .field("text", &"<redacted>")
                .field("delete_before", delete_before)
                .finish(),
            InputEvent::Key { key, down } => f
                .debug_struct("Key")
                .field("key", key)
                .field("down", down)
                .finish(),
            InputEvent::Modifier { modifier, down } => f
                .debug_struct("Modifier")
                .field("modifier", modifier)
                .field("down", down)
                .finish(),
            InputEvent::Letter { letter, down } => f
                .debug_struct("Letter")
                .field("letter", letter)
                .field("down", down)
                .finish(),
        }
    }
}

/// The platform injection seam. Implementations must be cheap and
/// non-blocking: movement arrives at up to 120 updates per second.
pub trait InputInjector: Send + Sync {
    fn inject(&self, event: InputEvent);

    /// FR-12: the live tray error when injection is blocked (e.g. denied or
    /// revoked Wayland consent), or `None` while input flows. Queried from
    /// the tray snapshot; must stay cheap.
    fn status_error(&self) -> Option<String> {
        None
    }

    /// Issue #25 (Q29/D2): re-request input permission (Wayland portal
    /// consent) **without** restarting the agent process — the recovery
    /// path when the input-unavailable state shows "Request input
    /// permission again". Default: nothing to re-request (Windows/X11
    /// have no standing consent to renew). Must not block the tray.
    fn request_permission_again(&self) {}

    /// Issue #25 (D1.4): the backend name for the Setup-help status
    /// line (e.g. "SendInput (Windows)", "XTest (X11)",
    /// "RemoteDesktop portal EIS (Wayland)"). Default generic.
    fn backend_label(&self) -> &'static str {
        "the platform input injector"
    }
}

/// Test double that records every event instead of touching the OS.
#[cfg(test)]
#[derive(Default)]
pub struct RecordingInjector {
    events: std::sync::Mutex<Vec<InputEvent>>,
    /// Issue #25: how often permission was re-requested via the tray item.
    permission_requests: std::sync::Mutex<usize>,
}

#[cfg(test)]
impl RecordingInjector {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn events(&self) -> Vec<InputEvent> {
        self.events.lock().unwrap().clone()
    }

    pub fn permission_request_count(&self) -> usize {
        *self.permission_requests.lock().unwrap()
    }
}

#[cfg(test)]
impl InputInjector for RecordingInjector {
    fn inject(&self, event: InputEvent) {
        self.events.lock().unwrap().push(event);
    }

    fn request_permission_again(&self) {
        *self.permission_requests.lock().unwrap() += 1;
    }
}

/// Windows 10/11 slice: `SendInput` at user level (ADR-0002). It cannot reach
/// elevated windows or UAC prompts; a privileged service is 1.1.
#[cfg(windows)]
pub mod windows;

/// The same seam off Windows/Linux: platforms Kemon 1.0 does not ship.
/// Input is accepted by the protocol but goes nowhere, loudly rather than
/// silently.
#[cfg(not(any(windows, target_os = "linux")))]
pub mod windows {
    use crate::injector::{InputEvent, InputInjector};

    pub struct SendInputInjector;

    impl SendInputInjector {
        pub fn new() -> Self {
            eprintln!("input injection is not implemented on this platform yet");
            Self
        }
    }

    impl InputInjector for SendInputInjector {
        fn inject(&self, event: InputEvent) {
            // InputEvent's Debug redacts typed text, so this stays §12-safe
            // for Text events too.
            eprintln!("dropped input event, no injector on this platform yet: {event:?}");
        }
    }
}

/// FR-12 Linux injection (SPEC section 7, ADR-0003): XTest on X11, portal
/// EIS on Wayland, `uinput` opt-in fallback. The pure key tables live in
/// `linux_keys` on every platform so they are unit-tested everywhere.
pub mod linux;
pub mod linux_keys;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn debug_output_redacts_typed_text() {
        // SPEC section 12: typed text must never reach a log line, even via
        // `{:?}` on the platform-neutral event type (all platforms).
        let event = InputEvent::Text {
            text: "secret 😀".into(),
            delete_before: 2,
        };
        let rendered = format!("{event:?}");
        assert!(
            !rendered.contains("secret"),
            "log output must not contain typed text"
        );
        assert!(rendered.contains("delete_before: 2"));
    }

    #[test]
    fn special_key_ids_are_stable_and_distinct_from_mouse_buttons() {
        // Held-input ids are the single namespace shared by buttons and
        // keys inside a Session; a key id must never alias a button id.
        for key in SpecialKey::ALL {
            assert_eq!(SpecialKey::from_id(key.id()), Some(key));
            assert_ne!(key.id(), MouseButton::Left.id());
            assert_ne!(key.id(), MouseButton::Right.id());
            assert_ne!(key.id(), 0);
        }
        assert_eq!(
            SpecialKey::ALL.len(),
            13,
            "FR-08 lists 13 keys (F1-F12 are 1.1)"
        );
        assert_eq!(SpecialKey::from_id(0), None);
        assert_eq!(SpecialKey::from_id(3), None);
        assert_eq!(SpecialKey::from_id(29), None);
    }

    #[test]
    fn mouse_button_ids_are_stable_and_non_zero() {
        assert_eq!(MouseButton::Left.id(), 1);
        assert_eq!(MouseButton::Right.id(), 2);
        assert_eq!(MouseButton::from_id(1), Some(MouseButton::Left));
        assert_eq!(MouseButton::from_id(2), Some(MouseButton::Right));
        assert_eq!(MouseButton::from_id(0), None, "zero is not a session");
        assert_eq!(MouseButton::from_id(3), None);
    }

    #[test]
    fn fr09_modifier_ids_are_stable_and_alias_no_other_input() {
        // FR-09 modifiers live in the same held-input id namespace as mouse
        // buttons (1-2) and FR-08 special keys (16-28): stable, non-zero,
        // and never aliasing either (a released id must map to one input).
        for modifier in Modifier::ALL {
            assert_eq!(Modifier::from_id(modifier.id()), Some(modifier));
            assert_ne!(modifier.id(), 0);
            assert_eq!(MouseButton::from_id(modifier.id()), None);
            assert_eq!(SpecialKey::from_id(modifier.id()), None);
        }
        assert_eq!(Modifier::ALL.len(), 4, "FR-09 lists Ctrl, Alt, Shift, Win");
        assert_eq!(Modifier::from_id(0), None);
    }

    #[test]
    fn fr09_letter_ids_round_trip_and_alias_no_other_input() {
        // Every ASCII letter a-z is a key code, and the id round-trips.
        for c in 'a'..='z' {
            let letter = Letter::from_char(c).expect("a-z is a letter key");
            assert_eq!(letter.as_char(), c);
            assert_eq!(Letter::from_id(letter.id()), Some(letter));
            assert_ne!(letter.id(), 0);
            assert_eq!(MouseButton::from_id(letter.id()), None);
            assert_eq!(SpecialKey::from_id(letter.id()), None);
            assert_eq!(Modifier::from_id(letter.id()), None);
        }
        assert_eq!(Letter::from_id(0), None);
        // Case matters on the wire (names are lowercase) and nothing beyond
        // ASCII a-z is a letter key: those travel as FR-07 Unicode text.
        for c in ['A', 'Z', 'É', 'é', '1', ' '] {
            assert_eq!(Letter::from_char(c), None, "{c:?} is not a letter key");
        }
    }
}
