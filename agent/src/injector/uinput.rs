//! FR-12 `uinput` fallback: a virtual evdev device (SPEC section 7).
//!
//! This is the documented opt-in fallback only — on X11 for apps that ignore
//! synthetic XTest events, and on Wayland only for compositors without
//! portal v2. It requires write access to `/dev/uinput` (root or a udev
//! rule); that requirement is documented in the README. Creating the
//! device is the permission gate: no access, no injector.
//!
//! The plan is a pure function of the event (evdev codes from
//! `linux_keys`), so it is unit-tested without `/dev/uinput`.

use crate::injector::linux_keys;
use crate::injector::{InputEvent, InputInjector, MouseButton};

/// evdev event types (`input-event-codes.h`).
pub const EV_KEY: u16 = 0x01;
pub const EV_REL: u16 = 0x02;
/// Relative axes.
pub const REL_X: u16 = 0x00;
pub const REL_Y: u16 = 0x01;
pub const REL_WHEEL: u16 = 0x08;
/// Buttons.
pub const BTN_LEFT: u32 = 0x110;
pub const BTN_RIGHT: u32 = 0x111;

/// One evdev event in platform-neutral terms. `emit` appends the
/// `SYN_REPORT` terminator per batch.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct EvdevEvent {
    pub type_: u16,
    pub code: u16,
    pub value: i32,
}

/// The evdev events for one accepted event, or `None` when it needs no OS
/// input. Text has no evdev equivalent (Unicode text is not a keycode), so
/// it is left to the primary paths.
pub fn plan(event: &InputEvent) -> Option<Vec<EvdevEvent>> {
    let key = |code: u32, down: bool| EvdevEvent {
        type_: EV_KEY,
        code: code as u16,
        value: if down { 1 } else { 0 },
    };
    match event {
        InputEvent::MoveRelative { dx, dy } => {
            if *dx == 0 && *dy == 0 {
                return None;
            }
            // One batch with both axes when both moved.
            let mut out = Vec::new();
            if *dx != 0 {
                out.push(EvdevEvent { type_: EV_REL, code: REL_X, value: *dx });
            }
            if *dy != 0 {
                out.push(EvdevEvent { type_: EV_REL, code: REL_Y, value: *dy });
            }
            Some(out)
        }
        InputEvent::Button { button, down } => {
            let code = match button {
                MouseButton::Left => BTN_LEFT,
                MouseButton::Right => BTN_RIGHT,
            };
            Some(vec![key(code, *down)])
        }
        InputEvent::Scroll { dy } => {
            // evdev REL_WHEEL is in notches: one unit per wheel step, and
            // positive scrolls up — the same sign convention as ours.
            let notches = dy / 120;
            if notches == 0 {
                return None;
            }
            Some(vec![EvdevEvent { type_: EV_REL, code: REL_WHEEL, value: notches }])
        }
        InputEvent::Key { key: special, down } => {
            Some(vec![key(linux_keys::special_evdev(*special), *down)])
        }
        InputEvent::Modifier { modifier, down } => {
            Some(vec![key(linux_keys::modifier_evdev(*modifier), *down)])
        }
        InputEvent::Letter { letter, down } => {
            Some(vec![key(linux_keys::letter_evdev(*letter), *down)])
        }
        // Unicode text (FR-07) is a keymap/virtual-keyboard concern; the
        // uinput fallback carries keycodes only and cannot type text.
        InputEvent::Text { .. } => None,
    }
}

/// The `uinput` virtual device behind the seam. `emit(&mut self)` needs
/// `&mut`, so the device lives behind a mutex; each event is one batch
/// (`emit` appends `SYN_REPORT`). Linux-only: the pure plan above compiles
/// and is tested everywhere.
#[cfg(target_os = "linux")]
pub struct UinputInjector {
    device: std::sync::Mutex<evdev::uinput::VirtualDevice>,
}

#[cfg(not(target_os = "linux"))]
pub struct UinputInjector;

#[cfg(not(target_os = "linux"))]
impl UinputInjector {
    pub fn new() -> Result<Self, String> {
        Err("uinput injection is only available on Linux".into())
    }
}

#[cfg(not(target_os = "linux"))]
impl InputInjector for UinputInjector {
    fn inject(&self, _event: InputEvent) {}
}

#[cfg(target_os = "linux")]
impl UinputInjector {
    pub fn new() -> Result<Self, String> {
        use evdev::uinput::VirtualDevice;
        use evdev::{AttributeSet, KeyCode, RelativeAxisCode};

        let mut keys = AttributeSet::<KeyCode>::new();
        // Every key the agent can emit: specials, modifiers, letters, plus
        // the buttons a mouse device carries.
        for code in [
            KeyCode::KEY_ESC,
            KeyCode::KEY_TAB,
            KeyCode::KEY_ENTER,
            KeyCode::KEY_BACKSPACE,
            KeyCode::KEY_DELETE,
            KeyCode::KEY_HOME,
            KeyCode::KEY_END,
            KeyCode::KEY_PAGEUP,
            KeyCode::KEY_PAGEDOWN,
            KeyCode::KEY_UP,
            KeyCode::KEY_DOWN,
            KeyCode::KEY_LEFT,
            KeyCode::KEY_RIGHT,
            KeyCode::KEY_LEFTCTRL,
            KeyCode::KEY_LEFTALT,
            KeyCode::KEY_LEFTSHIFT,
            KeyCode::KEY_LEFTMETA,
            KeyCode::BTN_LEFT,
            KeyCode::BTN_RIGHT,
        ] {
            keys.insert(code);
        }
        for c in 'a'..='z' {
            let letter = crate::injector::Letter::from_char(c).expect("a-z");
            keys.insert(KeyCode(linux_keys::letter_evdev(letter) as u16));
        }
        let mut axes = AttributeSet::<RelativeAxisCode>::new();
        axes.insert(RelativeAxisCode::REL_X);
        axes.insert(RelativeAxisCode::REL_Y);
        axes.insert(RelativeAxisCode::REL_WHEEL);

        let device = VirtualDevice::builder()
            .map_err(|error| format!("uinput builder: {error}"))?
            .name(b"kemon-agent\x00")
            .with_keys(&keys)
            .map_err(|error| format!("uinput keys: {error}"))?
            .with_relative_axes(&axes)
            .map_err(|error| format!("uinput axes: {error}"))?
            .build()
            .map_err(|error| {
                format!(
                    "creating the uinput device failed ({error}); \
                     /dev/uinput needs write access (root or a udev rule)"
                )
            })?;
        Ok(Self {
            device: std::sync::Mutex::new(device),
        })
    }
}

#[cfg(target_os = "linux")]
impl InputInjector for UinputInjector {
    fn inject(&self, event: InputEvent) {
        if matches!(event, InputEvent::Text { .. }) {
            // Typed text cannot travel as keycodes on evdev; when uinput is
            // the chosen backend there is no other path, so say so loudly
            // (never the text itself -- SPEC section 12) instead of
            // silently dropping FR-07 text.
            eprintln!(
                "uinput fallback cannot type text (keycodes only); \
                 text input needs the XTest or portal-EIS path"
            );
            return;
        }
        let Some(events) = plan(&event) else {
            return;
        };
        let evdev_events: Vec<evdev::InputEvent> = events
            .iter()
            .map(|event| evdev::InputEvent::new(event.type_, event.code, event.value))
            .collect();
        let mut device = match self.device.lock() {
            Ok(guard) => guard,
            Err(poisoned) => poisoned.into_inner(),
        };
        if let Err(error) = device.emit(&evdev_events) {
            eprintln!("uinput emit failed: {error}");
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::injector::{Letter, Modifier, SpecialKey};

    #[test]
    fn motion_batches_both_axes_in_one_event_list() {
        assert_eq!(
            plan(&InputEvent::MoveRelative { dx: 3, dy: -2 }),
            Some(vec![
                EvdevEvent { type_: EV_REL, code: REL_X, value: 3 },
                EvdevEvent { type_: EV_REL, code: REL_Y, value: -2 },
            ])
        );
        assert_eq!(
            plan(&InputEvent::MoveRelative { dx: 3, dy: 0 }),
            Some(vec![EvdevEvent { type_: EV_REL, code: REL_X, value: 3 }])
        );
        assert_eq!(plan(&InputEvent::MoveRelative { dx: 0, dy: 0 }), None);
    }

    #[test]
    fn scroll_is_rel_wheel_notches_with_our_sign() {
        // Positive dy scrolls up; evdev REL_WHEEL positive is up too.
        assert_eq!(
            plan(&InputEvent::Scroll { dy: 240 }),
            Some(vec![EvdevEvent { type_: EV_REL, code: REL_WHEEL, value: 2 }])
        );
        assert_eq!(
            plan(&InputEvent::Scroll { dy: -120 }),
            Some(vec![EvdevEvent { type_: EV_REL, code: REL_WHEEL, value: -1 }])
        );
        assert_eq!(plan(&InputEvent::Scroll { dy: 60 }), None, "sub-notch is dropped");
        assert_eq!(plan(&InputEvent::Scroll { dy: 0 }), None);
    }

    #[test]
    fn buttons_and_keys_use_their_evdev_codes() {
        assert_eq!(
            plan(&InputEvent::Button { button: MouseButton::Left, down: true }),
            Some(vec![EvdevEvent { type_: EV_KEY, code: BTN_LEFT as u16, value: 1 }])
        );
        assert_eq!(
            plan(&InputEvent::Button { button: MouseButton::Right, down: false }),
            Some(vec![EvdevEvent { type_: EV_KEY, code: BTN_RIGHT as u16, value: 0 }])
        );
        assert_eq!(
            plan(&InputEvent::Key { key: SpecialKey::Enter, down: true }),
            Some(vec![EvdevEvent { type_: EV_KEY, code: 28, value: 1 }])
        );
        assert_eq!(
            plan(&InputEvent::Modifier { modifier: Modifier::Ctrl, down: true }),
            Some(vec![EvdevEvent { type_: EV_KEY, code: 29, value: 1 }])
        );
        assert_eq!(
            plan(&InputEvent::Letter { letter: Letter::from_char('c').unwrap(), down: false }),
            Some(vec![EvdevEvent { type_: EV_KEY, code: 46, value: 0 }])
        );
    }

    #[test]
    fn text_has_no_evdev_plan() {
        // FR-07 Unicode text cannot travel as keycodes; the uinput fallback
        // is keycodes-only, so text is skipped rather than garbled.
        assert_eq!(
            plan(&InputEvent::Text { text: "héllo😀".into(), delete_before: 1 }),
            None
        );
    }
}
