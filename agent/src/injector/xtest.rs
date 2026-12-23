//! FR-12 X11 injection: XTest is the primary path on X11 (SPEC section 7).
//!
//! The plan is a pure function of the event, the keyboard mapping (keysym →
//! physical keycode, plus the free-keycode pool for Unicode keysyms) and the
//! pointer position for scroll, so it is unit-tested without an X server;
//! the adapter only translates the plan into `xtest_fake_input` requests.
//!
//! Notes from the XTEST protocol (xextproto): event types 2/3/4/5/6 are
//! KeyPress/KeyRelease/ButtonPress/ButtonRelease/MotionNotify; motion
//! `detail != 0` means relative rootX/rootY deltas; scroll is button 4/5
//! presses (no release semantics — the core protocol has none).

use crate::injector::linux_keys;
use crate::injector::{InputEvent, InputInjector, Letter, Modifier, MouseButton, SpecialKey};

// Core protocol event types, which double as the XTEST FAKE_EVENT_TYPEs.
pub const KEY_PRESS: u8 = 2;
pub const KEY_RELEASE: u8 = 3;
pub const BUTTON_PRESS: u8 = 4;
pub const BUTTON_RELEASE: u8 = 5;
pub const MOTION_NOTIFY: u8 = 6;

/// One `xtest_fake_input` request, in platform-neutral terms.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct FakeInput {
    pub type_: u8,
    /// Keycode for key events, button number for button events, 1 for
    /// relative motion.
    pub detail: u8,
    /// Relative motion deltas, absolute coordinates, or (0, 0).
    pub x: i16,
    pub y: i16,
}

impl FakeInput {
    fn key(keycode: u8, down: bool) -> Self {
        Self {
            type_: if down { KEY_PRESS } else { KEY_RELEASE },
            detail: keycode,
            x: 0,
            y: 0,
        }
    }

    fn button(button: u8, down: bool) -> Self {
        Self {
            type_: if down { BUTTON_PRESS } else { BUTTON_RELEASE },
            detail: button,
            x: 0,
            y: 0,
        }
    }
}

/// The keyboard mapping the plan needs: the keycode for each keysym, and a
/// pool of spare keycodes for Unicode keysyms that no key produces yet.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct KeyMap {
    /// Flat keysym list with `keysyms_per_keycode` entries per keycode,
    /// starting at `first_keycode`.
    pub first_keycode: u8,
    pub keysyms_per_keycode: usize,
    pub keysyms: Vec<u32>,
    /// Spare keycodes allocated for transient Unicode keysyms, owned by the
    /// injector (remapped at injection time, restored at release).
    pub free_keycodes: Vec<u8>,
}

impl KeyMap {
    /// The physical keycode carrying `keysym`, if any. Level 0 is preferred
    /// (unshifted); any level counts — XTest presses the physical key, and
    /// the *layout*, not this lookup, decides what it means.
    pub fn keycode_for(&self, keysym: u32) -> Option<u8> {
        let per = self.keysyms_per_keycode;
        if per == 0 {
            return None;
        }
        let mut shifted: Option<u8> = None;
        for (index, &sym) in self.keysyms.iter().enumerate() {
            if sym == keysym {
                let keycode = self.first_keycode + (index / per) as u8;
                if index % per == 0 {
                    return Some(keycode);
                }
                shifted.get_or_insert(keycode);
            }
        }
        shifted
    }

}

/// The XTEST requests for one accepted event, or `None` when the event needs
/// no OS input (zero move/scroll, or a key with no keycode). `pointer` is
/// the current absolute position, needed for scroll (an absolute motion
/// followed by button 4/5 presses).
pub fn plan(event: &InputEvent, keys: &KeyMap, pointer: (i16, i16)) -> Option<Vec<FakeInput>> {
    match event {
        InputEvent::MoveRelative { dx, dy } => {
            if *dx == 0 && *dy == 0 {
                return None;
            }
            Some(vec![FakeInput {
                type_: MOTION_NOTIFY,
                detail: 1, // relative
                x: (*dx).clamp(i16::MIN as i32, i16::MAX as i32) as i16,
                y: (*dy).clamp(i16::MIN as i32, i16::MAX as i32) as i16,
            }])
        }
        InputEvent::Button { button, down } => {
            let number = match button {
                MouseButton::Left => 1,
                MouseButton::Right => 3,
            };
            Some(vec![FakeInput::button(number, *down)])
        }
        InputEvent::Scroll { dy } => {
            if *dy == 0 {
                return None;
            }
            // One notch per accumulated 120 units, truncated toward zero --
            // the same rule as the EIS/uinput backends. Leftover sub-notch
            // motion belongs to the Phone (it batches per frame).
            let notches = dy / 120;
            if notches == 0 {
                return None;
            }
            let detail: u8 = if notches > 0 { 4 } else { 5 }; // 4 = up, 5 = down
            let count = notches.unsigned_abs() as usize;
            let mut out = vec![FakeInput {
                type_: MOTION_NOTIFY,
                detail: 0, // absolute, at the current position
                x: pointer.0,
                y: pointer.1,
            }];
            for _ in 0..count {
                out.push(FakeInput::button(detail, true));
                out.push(FakeInput::button(detail, false));
            }
            Some(out)
        }
        InputEvent::Key { key, down } => {
            let keycode = keys.keycode_for(linux_keys::special_keysym(*key))?;
            Some(vec![FakeInput::key(keycode, *down)])
        }
        InputEvent::Modifier { modifier, down } => {
            let keycode = keys.keycode_for(linux_keys::modifier_keysym(*modifier))?;
            Some(vec![FakeInput::key(keycode, *down)])
        }
        InputEvent::Letter { letter, down } => {
            let keycode = keys.keycode_for(linux_keys::letter_keysym(*letter))?;
            Some(vec![FakeInput::key(keycode, *down)])
        }
        // Text needs the mapping mutation (spare keycode) and lands in the
        // adapter's dedicated path.
        InputEvent::Text { .. } => None,
    }
}

/// The text path: `delete_before` Backspace presses, then one press/release
/// per character on the keycode carrying its Unicode keysym -- an existing
/// mapping when there is one, a spare keycode otherwise. A spare is recycled
/// after each character (remap, press, restore), so any number of unmapped
/// characters type correctly; only a server with no spare keycode at all
/// skips characters (counted in the returned number, logged generically by
/// the adapter -- never the text itself, SPEC section 12).
pub fn plan_text(
    text: &str,
    delete_before: u32,
    keys: &KeyMap,
    backspace_keycode: u8,
) -> (Vec<FakeInput>, Vec<(u8, u32)>, usize) {
    let mut out = Vec::new();
    let mut bindings: Vec<(u8, u32)> = Vec::new();
    let mut skipped = 0usize;
    for _ in 0..delete_before {
        out.push(FakeInput::key(backspace_keycode, true));
        out.push(FakeInput::key(backspace_keycode, false));
    }
    let spare = keys.free_keycodes.first().copied();
    for ch in text.chars() {
        let keysym = linux_keys::unicode_keysym(ch);
        let keycode = match keys.keycode_for(keysym) {
            Some(keycode) => keycode,
            None => match spare {
                Some(keycode) => {
                    bindings.push((keycode, keysym));
                    keycode
                }
                None => {
                    skipped += 1;
                    continue;
                }
            },
        };
        out.push(FakeInput::key(keycode, true));
        out.push(FakeInput::key(keycode, false));
    }
    (out, bindings, skipped)
}

/// The XTest injector behind the platform-neutral seam. Owns one X
/// connection; `inject` is called from the control/movement threads, so the
/// connection lives behind a mutex and each event flushes (XTest requests
/// are fire-and-forget VoidCookies; syncing per event would add latency).
/// Linux-only: the pure plan above compiles and is tested everywhere.
#[cfg(target_os = "linux")]
pub struct XTestInjector {
    inner: std::sync::Mutex<XTestInner>,
}

#[cfg(not(target_os = "linux"))]
pub struct XTestInjector;

#[cfg(not(target_os = "linux"))]
impl XTestInjector {
    pub fn new() -> Result<Self, String> {
        Err("XTest injection is only available on Linux".into())
    }
}

#[cfg(not(target_os = "linux"))]
impl InputInjector for XTestInjector {
    fn inject(&self, _event: InputEvent) {}
}

#[cfg(target_os = "linux")]
struct XTestInner {
    conn: x11rb::rust_connection::RustConnection,
    root: u32,
    keys: KeyMap,
    backspace_keycode: u8,
    /// (keycode, original keysyms) for spares currently remapped for text.
    remapped: Vec<(u8, Vec<u32>)>,
}

#[cfg(target_os = "linux")]
impl XTestInjector {
    pub fn new() -> Result<Self, String> {
        use x11rb::connection::Connection as _;
        use x11rb::protocol::xproto::ConnectionExt as _;

        let (conn, screen_num) =
            x11rb::connect(None).map_err(|error| format!("connect to X server: {error}"))?;
        let root = conn.setup().roots[screen_num].root;
        let first = conn.setup().min_keycode;
        let last = conn.setup().max_keycode;
        let reply = conn
            .get_keyboard_mapping(first, last.wrapping_sub(first).wrapping_add(1))
            .map_err(|error| format!("get keyboard mapping: {error}"))?
            .reply()
            .map_err(|error| format!("keyboard mapping reply: {error}"))?;
        let keysyms_per_keycode = reply.keysyms_per_keycode as usize;
        let keysyms = reply.keysyms;
        // Spare keycodes: slots whose group is entirely NoSymbol and which
        // no modifier mapping claims. The last few are kept free by most
        // servers; taking up to four is plenty for one text event.
        let mut free_keycodes = Vec::new();
        if keysyms_per_keycode > 0 {
            for index in 0..keysyms.len() / keysyms_per_keycode {
                let group = &keysyms[index * keysyms_per_keycode..(index + 1) * keysyms_per_keycode];
                if group.iter().all(|&sym| sym == 0) {
                    free_keycodes.push(first + index as u8);
                    if free_keycodes.len() == 4 {
                        break;
                    }
                }
            }
        }
        let keys = KeyMap {
            first_keycode: first,
            keysyms_per_keycode,
            keysyms,
            free_keycodes,
        };
        let backspace_keycode = keys
            .keycode_for(linux_keys::special_keysym(SpecialKey::Backspace))
            .ok_or_else(|| "no Backspace keycode in the X keyboard mapping".to_string())?;
        Ok(Self {
            inner: std::sync::Mutex::new(XTestInner {
                conn,
                root,
                keys,
                backspace_keycode,
                remapped: Vec::new(),
            }),
        })
    }
}

#[cfg(target_os = "linux")]
impl InputInjector for XTestInjector {
    fn inject(&self, event: InputEvent) {
        let mut inner = match self.inner.lock() {
            Ok(guard) => guard,
            Err(poisoned) => poisoned.into_inner(),
        };
        match &event {
            InputEvent::Text { text, delete_before } => {
                inner.inject_text(text, *delete_before);
            }
            _ => {
                let pointer = inner.pointer_position();
                if let Some(requests) = plan(&event, &inner.keys, pointer) {
                    inner.send_all(&requests);
                }
            }
        }
    }
}

#[cfg(target_os = "linux")]
impl XTestInner {
    fn pointer_position(&self) -> (i16, i16) {
        use x11rb::connection::Connection as _;
        use x11rb::protocol::xproto::ConnectionExt as _;
        match self.conn.query_pointer(self.root) {
            Ok(cookie) => match cookie.reply() {
                Ok(reply) => (reply.root_x, reply.root_y),
                Err(_) => (0, 0),
            },
            Err(_) => (0, 0),
        }
    }

    fn send_all(&mut self, requests: &[FakeInput]) {
        use x11rb::connection::Connection as _;
        use x11rb::protocol::xtest::ConnectionExt as _;
        for request in requests {
            let root = if request.type_ == MOTION_NOTIFY {
                self.root
            } else {
                0
            };
            if let Err(error) = self.conn.xtest_fake_input(
                request.type_,
                request.detail,
                0,
                root,
                request.x,
                request.y,
                0,
            ) {
                // Generic: never logs event payloads beyond the platform
                // Debug, which redacts typed text (SPEC section 12).
                eprintln!("XTestFakeInput failed: {error}");
                break;
            }
        }
        let _ = self.conn.flush();
    }

    fn inject_text(&mut self, text: &str, delete_before: u32) {
        use x11rb::connection::Connection as _;
        use x11rb::protocol::xproto::ConnectionExt as _;

        self.restore_remapped();
        let (requests, bindings, skipped) =
            plan_text(text, delete_before, &self.keys, self.backspace_keycode);
        if skipped > 0 {
            eprintln!("skipped {skipped} character(s) with no spare keycode on this X server");
        }
        // Remap the spare to each Unicode keysym in turn, pressing between
        // remaps: the requests interleave with the bindings, so send in
        // plan order, remapping just before each spare press. The plan's
        // Backspace and already-mapped presses need no remap.
        let mut binding_index = 0usize;
        for request in &requests {
            if binding_index < bindings.len()
                && request.type_ == KEY_PRESS
                && request.detail == bindings[binding_index].0
            {
                self.restore_remapped();
                let (keycode, keysym) = bindings[binding_index];
                binding_index += 1;
                self.remap_spare(keycode, keysym);
            }
            self.send_all(std::slice::from_ref(request));
        }
        self.restore_remapped();
    }

    /// Remap one spare keycode to a Unicode keysym for the next press.
    fn remap_spare(&mut self, keycode: u8, keysym: u32) {
        use x11rb::connection::Connection as _;
        use x11rb::protocol::xproto::ConnectionExt as _;

        let per = self.keys.keysyms_per_keycode;
        if per == 0 {
            return;
        }
        let index = (keycode - self.keys.first_keycode) as usize;
        let start = index * per;
        if start + per > self.keys.keysyms.len() {
            return;
        }
        let original = self.keys.keysyms[start..start + per].to_vec();
        let mut replacement = vec![0u32; per];
        replacement[0] = keysym;
        self.remapped.push((keycode, original));
        if let Err(error) = self.conn.change_keyboard_mapping(1, keycode, per as u8, &replacement) {
            eprintln!("remapping a spare keycode for text failed: {error}");
        }
    }

    /// Restore every spare keycode remapped for text to its original
    /// (NoSymbol) group, so the user's keyboard mapping is unchanged.
    fn restore_remapped(&mut self) {
        use x11rb::connection::Connection as _;
        use x11rb::protocol::xproto::ConnectionExt as _;
        let remapped = std::mem::take(&mut self.remapped);
        for (keycode, original) in remapped {
            let per = self.keys.keysyms_per_keycode as u8;
            if let Err(error) = self.conn.change_keyboard_mapping(1, keycode, per, &original) {
                eprintln!("restoring a spare keycode after text failed: {error}");
            }
        }
    }
}

#[cfg(target_os = "linux")]
impl Drop for XTestInner {
    fn drop(&mut self) {
        self.restore_remapped();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::injector::linux_keys;

    /// A tiny fake mapping: keycodes 8.., level 0 + level 1 per keycode.
    /// 'Circular' slots (all zero) are the spare pool.
    fn keymap() -> KeyMap {
        // (level0, level1) per keycode, starting at keycode 8.
        let groups: [(u32, u32); 12] = [
            (0, 0),                                                     // 8 spare
            (0xFFE1, 0xFFE2),                                           // 9 Shift_L/R
            (linux_keys::special_keysym(SpecialKey::Escape), 0),        // 10 Escape
            (linux_keys::special_keysym(SpecialKey::Backspace), 0),     // 11 BackSpace
            (linux_keys::modifier_keysym(Modifier::Ctrl), 0xFFE4),      // 12 Control_L/R
            (linux_keys::letter_keysym(Letter::from_char('a').unwrap()), {
                linux_keys::letter_keysym(Letter::from_char('a').unwrap())
            }),                                                         // 13 a / A-ish
            (linux_keys::special_keysym(SpecialKey::ArrowUp), 0),       // 14 Up
            (linux_keys::modifier_keysym(Modifier::Win), 0),            // 15 Super_L
            (linux_keys::unicode_keysym('é'), 0),                       // 16 é already mapped
            (0, 0),                                                     // 17 spare
            (0, 0),                                                     // 18 spare
            (0, 0),                                                     // 19 spare
        ];
        let mut keysyms = Vec::new();
        for (level0, level1) in groups {
            keysyms.push(level0);
            keysyms.push(level1);
        }
        KeyMap {
            first_keycode: 8,
            keysyms_per_keycode: 2,
            keysyms,
            free_keycodes: vec![8, 17, 18, 19],
        }
    }

    #[test]
    fn relative_motion_is_one_relative_motion_notify() {
        let requests = plan(
            &InputEvent::MoveRelative { dx: 12, dy: -3 },
            &keymap(),
            (100, 200),
        )
        .expect("a move");
        assert_eq!(
            requests,
            vec![FakeInput {
                type_: MOTION_NOTIFY,
                detail: 1,
                x: 12,
                y: -3
            }]
        );
        assert_eq!(
            plan(&InputEvent::MoveRelative { dx: 0, dy: 0 }, &keymap(), (0, 0)),
            None,
            "zero motion needs no OS input"
        );
    }

    #[test]
    fn buttons_map_to_core_button_numbers() {
        let keys = keymap();
        assert_eq!(
            plan(&InputEvent::Button { button: MouseButton::Left, down: true }, &keys, (0, 0)),
            Some(vec![FakeInput::button(1, true)])
        );
        assert_eq!(
            plan(&InputEvent::Button { button: MouseButton::Right, down: false }, &keys, (0, 0)),
            Some(vec![FakeInput::button(3, false)])
        );
    }

    #[test]
    fn scroll_warps_to_the_pointer_then_presses_button_4_or_5() {
        // Positive dy scrolls up (button 4); each 120 units is one notch.
        let keys = keymap();
        let requests = plan(&InputEvent::Scroll { dy: 240 }, &keys, (50, 60)).expect("scroll");
        assert_eq!(
            requests,
            vec![
                FakeInput { type_: MOTION_NOTIFY, detail: 0, x: 50, y: 60 },
                FakeInput::button(4, true),
                FakeInput::button(4, false),
                FakeInput::button(4, true),
                FakeInput::button(4, false),
            ]
        );
        let down = plan(&InputEvent::Scroll { dy: -120 }, &keys, (50, 60)).expect("scroll");
        assert_eq!(down[1], FakeInput::button(5, true));
        assert_eq!(down[2], FakeInput::button(5, false));
        assert_eq!(
            plan(&InputEvent::Scroll { dy: 119 }, &keys, (50, 60)),
            None,
            "sub-notch scroll is the Phone's business (it batches per frame)"
        );
        assert_eq!(plan(&InputEvent::Scroll { dy: 0 }, &keys, (50, 60)), None);
    }

    #[test]
    fn special_modifier_and_letter_keys_resolve_through_the_keyboard_mapping() {
        let keys = keymap();
        assert_eq!(
            plan(&InputEvent::Key { key: SpecialKey::Escape, down: true }, &keys, (0, 0)),
            Some(vec![FakeInput::key(10, true)])
        );
        assert_eq!(
            plan(&InputEvent::Key { key: SpecialKey::ArrowUp, down: false }, &keys, (0, 0)),
            Some(vec![FakeInput::key(14, false)])
        );
        assert_eq!(
            plan(&InputEvent::Modifier { modifier: Modifier::Ctrl, down: true }, &keys, (0, 0)),
            Some(vec![FakeInput::key(12, true)])
        );
        assert_eq!(
            plan(&InputEvent::Modifier { modifier: Modifier::Win, down: true }, &keys, (0, 0)),
            Some(vec![FakeInput::key(15, true)])
        );
        assert_eq!(
            plan(&InputEvent::Letter { letter: Letter::from_char('a').unwrap(), down: true }, &keys, (0, 0)),
            Some(vec![FakeInput::key(13, true)])
        );
        // A key with no keycode in this mapping produces nothing, not a guess.
        assert_eq!(
            plan(&InputEvent::Key { key: SpecialKey::Home, down: true }, &keys, (0, 0)),
            None
        );
        // Shift lives at level 0 of keycode 9 (preferred over any level).
        assert_eq!(keys.keycode_for(linux_keys::modifier_keysym(Modifier::Shift)), Some(9));
    }

    #[test]
    fn text_plan_replays_deletions_and_uses_existing_or_spare_keycodes() {
        let keys = keymap();
        // "éea": é already mapped at 16; 'e' and 'a' share spare 8 (remapped
        // per character), after two Backspace press/release pairs.
        let (requests, bindings, skipped) = plan_text("éea", 2, &keys, 11);
        assert_eq!(skipped, 0);
        assert_eq!(
            requests,
            vec![
                FakeInput::key(11, true),
                FakeInput::key(11, false),
                FakeInput::key(11, true),
                FakeInput::key(11, false),
                FakeInput::key(16, true),
                FakeInput::key(16, false),
                FakeInput::key(8, true),
                FakeInput::key(8, false),
                FakeInput::key(8, true),
                FakeInput::key(8, false),
            ]
        );
        assert_eq!(
            bindings,
            vec![
                (8, linux_keys::unicode_keysym('e')),
                (8, linux_keys::unicode_keysym('a')),
            ]
        );
    }

    #[test]
    fn text_plan_recycles_one_spare_for_any_number_of_unmapped_characters() {
        // Regression: the spare pool used to hand out a distinct keycode
        // per character, capping unmapped text at the pool size with
        // silent truncation. One spare, remapped per character, types all.
        let mut keys = keymap();
        keys.free_keycodes = vec![8];
        let (requests, bindings, skipped) = plan_text("eé😀a", 0, &keys, 11);
        assert_eq!(skipped, 0);
        assert_eq!(requests.len(), 8, "two presses per character");
        assert_eq!(
            bindings,
            vec![
                (8, linux_keys::unicode_keysym('e')),
                (8, linux_keys::unicode_keysym('😀')),
                (8, linux_keys::unicode_keysym('a')),
            ]
        );
    }

    #[test]
    fn text_plan_skips_characters_when_no_spare_keycode_remains() {
        // No spare at all: unmapped characters are counted (the adapter
        // logs generically), never pressed on a wrong key.
        let mut keys = keymap();
        keys.free_keycodes = vec![];
        let (requests, bindings, skipped) = plan_text("ea", 0, &keys, 11);
        assert_eq!(bindings, Vec::<(u8, u32)>::new());
        assert_eq!(skipped, 2, "both unmapped characters are counted as skipped");
        assert_eq!(requests.len(), 0, "nothing is pressed on a wrong key");
    }
}
