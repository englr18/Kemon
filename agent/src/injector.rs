//! FR-05 input injection seam: the platform-neutral last step after a control
//! or movement event has been accepted from a Paired Device (SPEC section 7).
//!
//! Windows is the 1.0 slice implemented here (`SendInput` at user level,
//! ADR-0002); Linux (XTest / portal EIS) reuses this same seam later. Held
//! inputs are tracked in [`crate::session`] as `u32` ids so that losing a
//! Session can release them.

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
        }
    }
}

/// The platform injection seam. Implementations must be cheap and
/// non-blocking: movement arrives at up to 120 updates per second.
pub trait InputInjector: Send + Sync {
    fn inject(&self, event: InputEvent);
}

/// Test double that records every event instead of touching the OS.
#[cfg(test)]
#[derive(Default)]
pub struct RecordingInjector {
    events: std::sync::Mutex<Vec<InputEvent>>,
}

#[cfg(test)]
impl RecordingInjector {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn events(&self) -> Vec<InputEvent> {
        self.events.lock().unwrap().clone()
    }
}

#[cfg(test)]
impl InputInjector for RecordingInjector {
    fn inject(&self, event: InputEvent) {
        self.events.lock().unwrap().push(event);
    }
}

/// Windows 10/11 slice: `SendInput` at user level (ADR-0002). It cannot reach
/// elevated windows or UAC prompts; a privileged service is 1.1.
#[cfg(windows)]
pub mod windows;

/// The same seam on platforms whose slice is still to come (XTest / portal
/// EIS, ADR-0003). Input is accepted by the protocol but goes nowhere yet,
/// loudly rather than silently.
#[cfg(not(windows))]
pub mod windows {
    use crate::injector::{InputEvent, InputInjector};

    pub struct SendInputInjector;

    impl SendInputInjector {
        pub fn new() -> Self {
            eprintln!("input injection is not implemented on this platform yet (Linux slice is a later FR)");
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
        assert!(!rendered.contains("secret"), "log output must not contain typed text");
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
        assert_eq!(SpecialKey::ALL.len(), 13, "FR-08 lists 13 keys (F1-F12 are 1.1)");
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
}