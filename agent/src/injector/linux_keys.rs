//! FR-12 Linux key tables: every logical key code (`SpecialKey`, `Modifier`,
//! `Letter`) mapped to its X11 keysym and its Linux evdev code (SPEC section
//! 7). These are the platform-neutral facts behind the two Linux injectors:
//! XTest speaks X11 keycodes derived from keysyms (`xtest.rs`), the EIS
//! sender and the `uinput` fallback speak evdev codes (`eis.rs`, `uinput.rs`).
//!
//! The values are independently known constants from `keysymdef.h` and
//! `linux/input-event-codes.h`, not derived from any library this agent links.

use crate::injector::{Letter, Modifier, SpecialKey};

/// X11 keysyms for the FR-08 special keys (`XK_*` constants from
/// `keysymdef.h`): Escape, Tab, Return, BackSpace, Delete, Home, End,
/// Prior, Next and the arrow keys.
pub fn special_keysym(key: SpecialKey) -> u32 {
    match key {
        SpecialKey::Escape => 0xFF1B,     // XK_Escape
        SpecialKey::Tab => 0xFF09,        // XK_Tab
        SpecialKey::Enter => 0xFF0D,      // XK_Return
        SpecialKey::Backspace => 0xFF08,  // XK_BackSpace
        SpecialKey::Delete => 0xFFFF,     // XK_Delete
        SpecialKey::Home => 0xFF50,       // XK_Home
        SpecialKey::End => 0xFF57,        // XK_End
        SpecialKey::PageUp => 0xFF55,     // XK_Prior
        SpecialKey::PageDown => 0xFF56,   // XK_Next
        SpecialKey::ArrowUp => 0xFF52,    // XK_Up
        SpecialKey::ArrowDown => 0xFF54,  // XK_Down
        SpecialKey::ArrowLeft => 0xFF51,  // XK_Left
        SpecialKey::ArrowRight => 0xFF53, // XK_Right
    }
}

/// X11 keysyms for the FR-09 modifiers. Ctrl/Alt/Shift use the left-hand
/// keysyms (`Control_L`, `Alt_L`, `Shift_L`) — the same choice the Windows
/// injector makes with the generic VK codes; Win is `Super_L`.
pub fn modifier_keysym(modifier: Modifier) -> u32 {
    match modifier {
        Modifier::Ctrl => 0xFFE3,  // XK_Control_L
        Modifier::Alt => 0xFFE9,   // XK_Alt_L
        Modifier::Shift => 0xFFE1, // XK_Shift_L
        Modifier::Win => 0xFFEB,   // XK_Super_L
    }
}

/// The X11 keysym of a FR-09 letter key: the lowercase ASCII letter itself
/// (`XK_a` = 0x61 ... `XK_z` = 0x7A). Letter keys go through the server's
/// keymap like every other key, so the *keycode* is looked up from this
/// keysym at injection time (see `xtest.rs`).
pub fn letter_keysym(letter: Letter) -> u32 {
    letter.as_char() as u32
}

/// The Unicode codepoint keysym for one character: `0x01000000 + codepoint`
/// (`XK_ISO10646` / Unicode keysyms in `keysymdef.h`). This is how arbitrary
/// FR-07 text reaches an X11 server (see `xtest.rs`): the keysym is found in
/// the keyboard mapping, or temporarily bound to a spare keycode.
pub fn unicode_keysym(c: char) -> u32 {
    0x0100_0000 + c as u32
}

/// evdev (Linux input) codes for the FR-08 special keys (`KEY_*` in
/// `linux/input-event-codes.h`).
pub fn special_evdev(key: SpecialKey) -> u32 {
    match key {
        SpecialKey::Escape => 1,      // KEY_ESC
        SpecialKey::Tab => 15,        // KEY_TAB
        SpecialKey::Enter => 28,      // KEY_ENTER
        SpecialKey::Backspace => 14,  // KEY_BACKSPACE
        SpecialKey::Delete => 111,    // KEY_DELETE
        SpecialKey::Home => 102,      // KEY_HOME
        SpecialKey::End => 107,       // KEY_END
        SpecialKey::PageUp => 104,    // KEY_PAGEUP
        SpecialKey::PageDown => 109,  // KEY_PAGEDOWN
        SpecialKey::ArrowUp => 103,   // KEY_UP
        SpecialKey::ArrowDown => 108, // KEY_DOWN
        SpecialKey::ArrowLeft => 105, // KEY_LEFT
        SpecialKey::ArrowRight => 106, // KEY_RIGHT
    }
}

/// evdev codes for the FR-09 modifiers: the left-hand keys (`KEY_LEFTCTRL`
/// etc.), matching the Windows injector's left-hand VK choice.
pub fn modifier_evdev(modifier: Modifier) -> u32 {
    match modifier {
        Modifier::Ctrl => 29,  // KEY_LEFTCTRL
        Modifier::Alt => 56,   // KEY_LEFTALT
        Modifier::Shift => 42, // KEY_LEFTSHIFT
        Modifier::Win => 125,  // KEY_LEFTMETA
    }
}

/// evdev code of a FR-09 letter key: `KEY_Q` = 16 ... `KEY_Z` = 44, the
/// QWERTY-row order of the Linux evdev keymap (the same table the EIS
/// protocols and `uinput` speak).
pub fn letter_evdev(letter: Letter) -> u32 {
    match letter.as_char() {
        'q' => 16,
        'w' => 17,
        'e' => 18,
        'r' => 19,
        't' => 20,
        'y' => 21,
        'u' => 22,
        'i' => 23,
        'o' => 24,
        'p' => 25,
        'a' => 30,
        's' => 31,
        'd' => 32,
        'f' => 33,
        'g' => 34,
        'h' => 35,
        'j' => 36,
        'k' => 37,
        'l' => 38,
        'z' => 44,
        'x' => 45,
        'c' => 46,
        'v' => 47,
        'b' => 48,
        'n' => 49,
        'm' => 50,
        _ => unreachable!("Letter wraps an ASCII lowercase letter"),
    }
}

/// XKB key names for the FR-09 modifiers (without the angle brackets),
/// used to find the shift keycode in the EIS-provided keymap.
pub fn modifier_xkb_name(modifier: Modifier) -> &'static str {
    match modifier {
        Modifier::Ctrl => "LCTL",  // <LCTL>
        Modifier::Alt => "LALT",   // <LALT>
        Modifier::Shift => "LFSH", // <LFSH>
        Modifier::Win => "LWIN",   // <LWIN>
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_fr08_special_key_maps_to_its_known_x11_keysym() {
        // Independently known XK_* values from keysymdef.h.
        let expected = [
            (SpecialKey::Escape, 0xFF1B),
            (SpecialKey::Tab, 0xFF09),
            (SpecialKey::Enter, 0xFF0D),
            (SpecialKey::Backspace, 0xFF08),
            (SpecialKey::Delete, 0xFFFF),
            (SpecialKey::Home, 0xFF50),
            (SpecialKey::End, 0xFF57),
            (SpecialKey::PageUp, 0xFF55),
            (SpecialKey::PageDown, 0xFF56),
            (SpecialKey::ArrowUp, 0xFF52),
            (SpecialKey::ArrowDown, 0xFF54),
            (SpecialKey::ArrowLeft, 0xFF51),
            (SpecialKey::ArrowRight, 0xFF53),
        ];
        for (key, keysym) in expected {
            assert_eq!(special_keysym(key), keysym, "keysym for {key:?}");
        }
    }

    #[test]
    fn every_fr09_modifier_maps_to_its_known_x11_keysym() {
        // Independently known XK_* values from keysymdef.h.
        let expected = [
            (Modifier::Ctrl, 0xFFE3),
            (Modifier::Alt, 0xFFE9),
            (Modifier::Shift, 0xFFE1),
            (Modifier::Win, 0xFFEB),
        ];
        for (modifier, keysym) in expected {
            assert_eq!(modifier_keysym(modifier), keysym, "keysym for {modifier:?}");
        }
    }

    #[test]
    fn every_fr08_special_key_maps_to_its_known_evdev_code() {
        // Independently known KEY_* values from linux/input-event-codes.h.
        let expected = [
            (SpecialKey::Escape, 1),
            (SpecialKey::Tab, 15),
            (SpecialKey::Enter, 28),
            (SpecialKey::Backspace, 14),
            (SpecialKey::Delete, 111),
            (SpecialKey::Home, 102),
            (SpecialKey::End, 107),
            (SpecialKey::PageUp, 104),
            (SpecialKey::PageDown, 109),
            (SpecialKey::ArrowUp, 103),
            (SpecialKey::ArrowDown, 108),
            (SpecialKey::ArrowLeft, 105),
            (SpecialKey::ArrowRight, 106),
        ];
        for (key, code) in expected {
            assert_eq!(special_evdev(key), code, "evdev code for {key:?}");
        }
    }

    #[test]
    fn every_fr09_modifier_maps_to_its_known_evdev_code() {
        // Independently known KEY_* values from linux/input-event-codes.h.
        let expected = [
            (Modifier::Ctrl, 29),
            (Modifier::Alt, 56),
            (Modifier::Shift, 42),
            (Modifier::Win, 125),
        ];
        for (modifier, code) in expected {
            assert_eq!(modifier_evdev(modifier), code, "evdev code for {modifier:?}");
        }
    }

    #[test]
    fn fr09_letters_map_to_their_qwerty_row_evdev_codes_and_ascii_keysyms() {
        // The evdev letter table is the QWERTY rows in order
        // (KEY_Q=16..KEY_P=25, KEY_A=30..KEY_L=38, KEY_Z=44..KEY_M=50) and
        // the X11 letter keysym is the letter's own ASCII code.
        let expected = [
            ('q', 16), ('w', 17), ('e', 18), ('r', 19), ('t', 20), ('y', 21),
            ('u', 22), ('i', 23), ('o', 24), ('p', 25), ('a', 30), ('s', 31),
            ('d', 32), ('f', 33), ('g', 34), ('h', 35), ('j', 36), ('k', 37),
            ('l', 38), ('z', 44), ('x', 45), ('c', 46), ('v', 47), ('b', 48),
            ('n', 49), ('m', 50),
        ];
        assert_eq!(expected.len(), 26, "the full a-z range");
        for (c, code) in expected {
            let letter = Letter::from_char(c).expect("a lowercase letter");
            assert_eq!(letter_evdev(letter), code, "evdev code for KEY_{}", c.to_ascii_uppercase());
            assert_eq!(letter_keysym(letter), c as u32, "keysym for {c:?}");
        }
    }

    #[test]
    fn unicode_keysyms_follow_the_xk_iso10646_rule() {
        // XK_ISO10646 = 0x01000000 + codepoint (keysymdef.h).
        assert_eq!(unicode_keysym('a'), 0x0100_0061);
        assert_eq!(unicode_keysym('é'), 0x0100_00E9);
        assert_eq!(unicode_keysym('😀'), 0x0101_F600);
    }

    #[test]
    fn modifier_xkb_names_are_the_standard_left_hand_names() {
        // Canonical XKB key names for the left-hand modifiers.
        assert_eq!(modifier_xkb_name(Modifier::Ctrl), "LCTL");
        assert_eq!(modifier_xkb_name(Modifier::Alt), "LALT");
        assert_eq!(modifier_xkb_name(Modifier::Shift), "LFSH");
        assert_eq!(modifier_xkb_name(Modifier::Win), "LWIN");
    }
}
