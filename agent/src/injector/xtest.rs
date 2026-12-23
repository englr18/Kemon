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
use crate::injector::{
    InputEvent, InputInjector, Letter, Modifier, MouseButton, ScrollAccumulator, SpecialKey,
    WHEEL_DELTA,
};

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
    /// Delay in milliseconds before the server processes this request
    /// (XTest `time` field; 0 = `CurrentTime`, no delay). Button events
    /// carry a small hold/gap so rapid tap pairs get distinct server
    /// timestamps -- X11 toolkits ignore double-clicks whose presses
    /// share a timestamp (KDEConnect's X11 backend, and the issue #13
    /// X11 lab: double-tap never registered). Scroll steps carry the
    /// same spacing so back-to-back wheel presses are distinguishable.
    pub delay_ms: u32,
}

/// Hold time (ms) a button press is kept before its release, so a tap
/// is a timed press/release pair on the server clock rather than two
/// transitions at one timestamp. X11 double-click detection needs the
/// two presses of a double-click at distinct timestamps; KDEConnect's
/// X11 backend ships the same constant ("Some toolkits (e.g. Qt) ignore
/// double clicks whose presses have the same timestamp") and xdotool
/// uses 12 ms between press and release. 20 ms matches KDEConnect and
/// stays far inside every toolkit's double-click window. Tap-hold drag
/// is unaffected: its press stays down as long as the gesture holds it.
pub const BUTTON_HOLD_MS: u32 = 20;

/// Gap (ms) between successive button transitions of one burst (wheel
/// steps, or the press of the next click after a release), so each
/// transition lands at a distinct server timestamp. `release` carries
/// the hold; the following `press` carries this gap. 20 ms (KDEConnect)
/// keeps a scroll burst at a usable rate (~25 steps/s per burst) while
/// remaining far inside the double-click window.
pub const BUTTON_GAP_MS: u32 = 20;

/// Minimum interval (ms) between a button release and the next press of
/// the same button, enforced adapter-side: two rapid Phone taps arrive
/// back-to-back over the control channel, and without spacing their
/// presses can still share a server timestamp tick. The adapter delays
/// the second press so the pair reads as press/release/press/release
/// across distinct timestamps (the issue #13 X11 lab double-click
/// failure). 20 ms matches `BUTTON_HOLD_MS` (KDEConnect's double-click
/// spacing).
pub const MIN_PRESS_GAP_MS: u64 = 20;

impl FakeInput {
    fn key(keycode: u8, down: bool) -> Self {
        Self {
            type_: if down { KEY_PRESS } else { KEY_RELEASE },
            detail: keycode,
            x: 0,
            y: 0,
            delay_ms: 0,
        }
    }

    fn button(button: u8, down: bool) -> Self {
        Self {
            type_: if down { BUTTON_PRESS } else { BUTTON_RELEASE },
            detail: button,
            x: 0,
            y: 0,
            delay_ms: 0,
        }
    }

    /// A button press/release with an explicit server-side delay before
    /// it is processed (see `delay_ms`).
    fn button_timed(button: u8, down: bool, delay_ms: u32) -> Self {
        Self {
            delay_ms,
            ..Self::button(button, down)
        }
    }
}

/// The requests for one button *transition burst* of `count` wheel
/// steps (scroll) or one click pair, timed so each transition gets a
/// distinct server timestamp: the i-th press of a burst is preceded by
/// `BUTTON_GAP_MS` (the first press has no delay), and every release
/// follows its press by `BUTTON_HOLD_MS`. This is the XTest analogue of
/// Windows' distinct `SendInput` timestamps: without it, a Phone tap
/// (press+release back-to-back on the control channel) and the second
/// tap's press can all land within one server tick, and X11 toolkits
/// then see one click (or none) instead of a double-click.
fn timed_button_burst(button: u8, count: usize) -> Vec<FakeInput> {
    let mut out = Vec::with_capacity(count * 2);
    for i in 0..count {
        out.push(FakeInput::button_timed(
            button,
            true,
            if i == 0 { 0 } else { BUTTON_GAP_MS },
        ));
        out.push(FakeInput::button_timed(button, false, BUTTON_HOLD_MS));
    }
    out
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

/// The XTEST requests for one scroll event through the cross-event
/// [`ScrollAccumulator`]: sub-notch travel is retained between events
/// instead of being truncated away (the accumulator is what the
/// adapter owns; this wrapper keeps the seam testable as one pure
/// function). Returns `None` when no whole notch is due yet.
pub fn plan_scroll(
    acc: &mut ScrollAccumulator,
    dy: i32,
    pointer: (i16, i16),
) -> Option<Vec<FakeInput>> {
    let notches = acc.push(i64::from(dy));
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
        delay_ms: 0,
    }];
    out.extend(timed_button_burst(detail, count));
    Some(out)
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
                delay_ms: 0,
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
            // Whole notches only; the sub-notch remainder is carried by
            // the adapter's `ScrollAccumulator` (see `plan_scroll`). A
            // positive `dy` scrolls up (button 4); negative scrolls
            // down (button 5) -- the Phone's Reverse setting is already
            // applied to the sign before it reaches here.
            let notches = i64::from(*dy) / WHEEL_DELTA;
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
                delay_ms: 0,
            }];
            out.extend(timed_button_burst(detail, count));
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
    /// Cross-event sub-notch scroll remainder (`plan_scroll`): the
    /// Phone's continuous wheel units must accumulate to whole button
    /// 4/5 steps, never truncate per-event (the issue #13 X11 lab
    /// scroll failure -- the EIS bug fixed in 814c4dd, same code shape).
    scroll_acc: ScrollAccumulator,
    /// Last button-release instant per button (1 = left, 3 = right),
    /// for the minimum press-gap rule (`MIN_PRESS_GAP_MS`).
    last_release_ms: [Option<u64>; 4],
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
                scroll_acc: ScrollAccumulator::default(),
                last_release_ms: [None; 4],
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
            // Scroll goes through the cross-event accumulator: sub-notch
            // travel must survive between events (the stateless plan
            // would truncate it away -- the issue #13 X11 lab scroll
            // failure).
            InputEvent::Scroll { dy } => {
                let pointer = inner.pointer_position();
                if let Some(requests) = plan_scroll(&mut inner.scroll_acc, *dy, pointer) {
                    inner.send_all(&requests);
                }
            }
            // Buttons go through the press-gap rule: a release must be
            // followed by `MIN_PRESS_GAP_MS` before the next press of
            // the same button, so two rapid Phone taps land on distinct
            // server timestamps (X11 double-click; issue #13 lab). A
            // held press (tap-hold drag) is never disturbed -- only an
            // immediate re-press within the gap waits, and only until
            // the gap elapses.
            InputEvent::Button { button, down } => {
                let number = match button {
                    MouseButton::Left => 1,
                    MouseButton::Right => 3,
                };
                if *down {
                    inner.wait_press_gap(number);
                }
                let requests = vec![FakeInput::button(number, *down)];
                inner.send_all(&requests);
                if !*down {
                    inner.last_release_ms[number as usize] = Some(monotonic_millis());
                }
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
fn monotonic_millis() -> u64 {
    let ts = rustix::time::clock_gettime(rustix::time::ClockId::Monotonic);
    let secs = u64::try_from(ts.tv_sec).unwrap_or(0);
    secs.saturating_mul(1000)
        .saturating_add(u64::try_from(ts.tv_nsec / 1_000_000).unwrap_or(0))
}

/// Pure half of the press-gap rule: the extra delay (ms) a press must
/// wait so that at least `MIN_PRESS_GAP_MS` has passed since the last
/// release of the same button. Kept pure (and on every platform) so
/// the timing rule is unit-tested without an X server.
pub fn press_gap_delay_ms(last_release_ms: Option<u64>, now_ms: u64) -> u64 {
    match last_release_ms {
        None => 0,
        Some(released) => MIN_PRESS_GAP_MS
            .saturating_sub(now_ms.saturating_sub(released)),
    }
}

#[cfg(target_os = "linux")]
impl XTestInner {
    /// Wait (holding the inner lock -- this adapter is called from the
    /// control thread, and a 20 ms wait is far below any input latency
    /// budget) until the press-gap rule allows this press. Sleeping
    /// here rather than encoding a server-side XTest delay keeps the
    /// gap measured from the actual release instant on this clock.
    fn wait_press_gap(&mut self, button: u8) {
        let last = self.last_release_ms[button as usize];
        let delay = press_gap_delay_ms(last, monotonic_millis());
        if delay > 0 {
            std::thread::sleep(std::time::Duration::from_millis(delay));
        }
    }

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
                request.delay_ms,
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
                y: -3,
                delay_ms: 0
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
        // The stateless plan is now only the per-event shape; the
        // adapter routes scrolls through `plan_scroll` with its
        // accumulator (see below).
        let keys = keymap();
        let requests = plan(&InputEvent::Scroll { dy: 240 }, &keys, (50, 60)).expect("scroll");
        assert_eq!(
            requests,
            vec![
                FakeInput { type_: MOTION_NOTIFY, detail: 0, x: 50, y: 60, delay_ms: 0 },
                FakeInput::button_timed(4, true, 0),
                FakeInput::button_timed(4, false, BUTTON_HOLD_MS),
                FakeInput::button_timed(4, true, BUTTON_GAP_MS),
                FakeInput::button_timed(4, false, BUTTON_HOLD_MS),
            ]
        );
        let down = plan(&InputEvent::Scroll { dy: -120 }, &keys, (50, 60)).expect("scroll");
        assert_eq!(down[1], FakeInput::button_timed(5, true, 0));
        assert_eq!(down[2], FakeInput::button_timed(5, false, BUTTON_HOLD_MS));
        assert_eq!(plan(&InputEvent::Scroll { dy: 0 }, &keys, (50, 60)), None);
    }

    #[test]
    fn scroll_accumulates_sub_notch_travel_across_events() {
        // Issue #13 X11 lab: two-finger scroll never moved content.
        // The Phone sends wheel units continuously (120 per 48 px =
        // 2.5 units/px; real batches carry a few units per event), so
        // nearly every event is sub-notch. The old per-event `dy / 120`
        // truncated them all to zero (the EIS bug fixed in 814c4dd,
        // same code shape here). The remainder must carry across
        // events, and the emitted button 4/5 steps must be timed so
        // each transition lands at a distinct server timestamp.
        let keys = keymap();
        let mut acc = ScrollAccumulator::default();

        // A normal drag: 1 px of travel per flush (2-3 units/event)
        // must produce a wheel step once ~48 events accumulate.
        let mut emitted: Vec<FakeInput> = Vec::new();
        for _ in 0..48 {
            if let Some(requests) = plan_scroll(&mut acc, 3, (50, 60)) {
                emitted.extend(requests);
            }
        }
        assert_eq!(
            emitted,
            vec![
                FakeInput { type_: MOTION_NOTIFY, detail: 0, x: 50, y: 60, delay_ms: 0 },
                FakeInput::button_timed(4, true, 0),
                FakeInput::button_timed(4, false, BUTTON_HOLD_MS),
            ],
            "144 units of travel yields exactly one timed button-4 step"
        );
        assert_eq!(acc.remainder(), 24, "the sub-notch remainder survives");
        let _ = keys; // the scroll seam needs no keyboard mapping

        // Direction reversal cancels the remainder (toward-zero
        // truncation): -24 consumes the retained +24 before any step
        // fires in the new direction (button 5).
        assert_eq!(plan_scroll(&mut acc, -24, (50, 60)), None);
        assert_eq!(acc.remainder(), 0);
        assert_eq!(plan_scroll(&mut acc, -96, (50, 60)), None, "still sub-notch");
        let down = plan_scroll(&mut acc, -24, (50, 60)).expect("one notch down");
        assert_eq!(down[1], FakeInput::button_timed(5, true, 0));

        // Reverse scroll direction (Phone-side setting, applied to the
        // sign before the datagram): a positive dy still warps+presses
        // button 4, and a whole-notch event passes through immediately.
        let up = plan_scroll(&mut acc, 120, (50, 60)).expect("one notch up");
        assert_eq!(up[1], FakeInput::button_timed(4, true, 0));
        assert_eq!(plan_scroll(&mut acc, 0, (50, 60)), None);
    }

    #[test]
    fn scroll_accumulator_keeps_long_gestures_lossless() {
        // A long steady drag must emit exactly total/120 notches with
        // only the final remainder retained (no drift, no per-event loss).
        let mut acc = ScrollAccumulator::default();
        let mut notches = 0i64;
        for _ in 0..2000 {
            notches += acc.push(7);
        }
        assert_eq!(notches, 14_000 / WHEEL_DELTA);
        assert_eq!(acc.remainder(), 14_000 % WHEEL_DELTA);
        assert_eq!(acc.remainder(), 80);
    }

    #[test]
    fn rapid_tap_pairs_get_distinct_server_timestamps() {
        // Issue #13 X11 lab: double-tap never registered as a
        // double-click (single clicks worked). Two Phone taps arrive
        // as press/release/press/release with no spacing, and the
        // adapter sent each with XTest delay 0 -- all four transitions
        // could share one server timestamp tick, and X11 toolkits
        // ignore double-clicks whose presses share a timestamp
        // (KDEConnect's X11 backend comment). The rules at this seam:
        // (1) a burst's transitions are timed (hold + gap), and
        // (2) the adapter enforces a minimum release-to-press gap.
        let burst = timed_button_burst(1, 2);
        let delays: Vec<u32> = burst.iter().map(|r| r.delay_ms).collect();
        assert_eq!(
            delays,
            vec![0, BUTTON_HOLD_MS, BUTTON_GAP_MS, BUTTON_HOLD_MS],
            "press/release/press/release each land at a distinct timestamp"
        );
        assert!(BUTTON_HOLD_MS > 0 && BUTTON_GAP_MS > 0);

        // Press-gap rule: an immediate re-press waits the remainder of
        // MIN_PRESS_GAP_MS; a press after a human-scale pause does not.
        assert_eq!(press_gap_delay_ms(None, 1_000), 0, "no prior release: no wait");
        assert_eq!(press_gap_delay_ms(Some(1_000), 1_000), MIN_PRESS_GAP_MS, "instant re-press waits");
        assert_eq!(press_gap_delay_ms(Some(1_000), 1_000 + MIN_PRESS_GAP_MS / 2), MIN_PRESS_GAP_MS / 2);
        assert_eq!(press_gap_delay_ms(Some(1_000), 1_000 + MIN_PRESS_GAP_MS), 0, "gap elapsed: no wait");
        assert_eq!(press_gap_delay_ms(Some(1_000), 1_000 + 10 * MIN_PRESS_GAP_MS), 0);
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
