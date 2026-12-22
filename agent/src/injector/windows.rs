//! Windows 10/11 injection slice: `SendInput` at user level (SPEC section 7,
//! ADR-0002). The agent runs as a normal user, so elevated windows and UAC
//! prompts cannot receive synthetic input; a privileged service is 1.1.
//!
//! `SendInput` is reached through raw FFI so the agent stays free of a
//! windows-sys dependency; the structs below reproduce the exact Win32
//! `INPUT`/`MOUSEINPUT` layout used for mouse-only injection.

use crate::injector::{InputEvent, InputInjector, MouseButton, SpecialKey};

const INPUT_MOUSE: u32 = 0;
const INPUT_KEYBOARD: u32 = 1;

const MOUSEEVENTF_MOVE: u32 = 0x0001;
const MOUSEEVENTF_LEFTDOWN: u32 = 0x0002;
const MOUSEEVENTF_LEFTUP: u32 = 0x0004;
const MOUSEEVENTF_RIGHTDOWN: u32 = 0x0008;
const MOUSEEVENTF_RIGHTUP: u32 = 0x0010;
const MOUSEEVENTF_WHEEL: u32 = 0x0800;

const KEYEVENTF_EXTENDEDKEY: u32 = 0x0001;
const KEYEVENTF_KEYUP: u32 = 0x0002;
const KEYEVENTF_UNICODE: u32 = 0x0004;
const VK_BACKSPACE: u16 = 0x08;
const VK_TAB: u16 = 0x09;
const VK_RETURN: u16 = 0x0D;
const VK_ESCAPE: u16 = 0x1B;
const VK_PRIOR: u16 = 0x21;
const VK_NEXT: u16 = 0x22;
const VK_END: u16 = 0x23;
const VK_HOME: u16 = 0x24;
const VK_LEFT: u16 = 0x25;
const VK_UP: u16 = 0x26;
const VK_RIGHT: u16 = 0x27;
const VK_DOWN: u16 = 0x28;
const VK_DELETE: u16 = 0x2E;

/// FR-08: the Win32 virtual-key code for a special key, and whether it is
/// an extended key (navigation cluster / arrows — `KEYEVENTF_EXTENDEDKEY`,
/// so applications see the right scan code). The mapping is by logical
/// key, never by the letters/characters a layout would produce.
fn virtual_key(key: SpecialKey) -> (u16, bool) {
    match key {
        SpecialKey::Escape => (VK_ESCAPE, false),
        SpecialKey::Tab => (VK_TAB, false),
        SpecialKey::Enter => (VK_RETURN, false),
        SpecialKey::Backspace => (VK_BACKSPACE, false),
        SpecialKey::Delete => (VK_DELETE, true),
        SpecialKey::Home => (VK_HOME, true),
        SpecialKey::End => (VK_END, true),
        SpecialKey::PageUp => (VK_PRIOR, true),
        SpecialKey::PageDown => (VK_NEXT, true),
        SpecialKey::ArrowUp => (VK_UP, true),
        SpecialKey::ArrowDown => (VK_DOWN, true),
        SpecialKey::ArrowLeft => (VK_LEFT, true),
        SpecialKey::ArrowRight => (VK_RIGHT, true),
    }
}

#[repr(C)]
#[derive(Clone, Copy)]
struct MouseInput {
    dx: i32,
    dy: i32,
    mouse_data: u32,
    dw_flags: u32,
    time: u32,
    dw_extra_info: usize,
}

/// Win32 `KEYBDINPUT`. With `KEYEVENTF_UNICODE`, `scan` carries one UTF-16
/// code unit of the character to type and `vk` is unused — this is what
/// makes the result independent of the PC keyboard layout (FR-07, SPEC §5):
/// accented letters are single BMP units, emoji are surrogate pairs sent
/// as two units in order.
#[repr(C)]
#[derive(Clone, Copy)]
struct KeyboardInput {
    vk: u16,
    scan: u16,
    flags: u32,
    time: u32,
    dw_extra_info: usize,
}

/// Win32 `INPUT`: `kind` plus the union of its payloads, fixed to the
/// largest member (`MOUSEINPUT`, 32 bytes on 64-bit Windows) so the layout
/// and `cbSize` match what `SendInput` expects for both kinds.
#[repr(C)]
#[derive(Clone, Copy)]
union InputPayload {
    mouse: MouseInput,
    keyboard: KeyboardInput,
}

#[repr(C)]
#[derive(Clone, Copy)]
struct WinInput {
    kind: u32,
    payload: InputPayload,
}

impl Default for MouseInput {
    fn default() -> Self {
        Self {
            dx: 0,
            dy: 0,
            mouse_data: 0,
            dw_flags: 0,
            time: 0,
            dw_extra_info: 0,
        }
    }
}

impl WinInput {
    fn mouse() -> Self {
        Self {
            kind: INPUT_MOUSE,
            payload: InputPayload {
                mouse: MouseInput::default(),
            },
        }
    }

    fn keyboard(vk: u16, scan: u16, flags: u32) -> Self {
        Self {
            kind: INPUT_KEYBOARD,
            payload: InputPayload {
                keyboard: KeyboardInput {
                    vk,
                    scan,
                    flags,
                    time: 0,
                    dw_extra_info: 0,
                },
            },
        }
    }
}

#[link(name = "user32")]
extern "system" {
    fn SendInput(count: u32, inputs: *const WinInput, size: u32) -> u32;
}

/// True when the OS accepted the input.
unsafe fn send_input(input: WinInput) -> bool {
    let size = std::mem::size_of::<WinInput>() as u32;
    // SAFETY: `input` is a plain, fully-initialised Win32 INPUT struct and
    // `size` is its real size; SendInput only reads it.
    SendInput(1, &input, size) == 1
}

/// Send a batch in ONE `SendInput` call; true when every input was accepted.
/// Batching matters for text: a surrogate pair delivered in a single call
/// is reliably recombined by Windows text stacks.
unsafe fn send_inputs(inputs: &[WinInput]) -> bool {
    if inputs.is_empty() {
        return true;
    }
    let size = std::mem::size_of::<WinInput>() as u32;
    // SAFETY: `inputs` are plain, fully-initialised Win32 INPUT structs;
    // SendInput only reads them.
    SendInput(inputs.len() as u32, inputs.as_ptr(), size) == inputs.len() as u32
}

/// Flush the pending batch into `all_sent` (every input is attempted even
/// if an earlier batch failed).
fn flush_batch(batch: &mut Vec<WinInput>, all_sent: &mut bool) {
    if !batch.is_empty() {
        // SAFETY: see `send_inputs`.
        *all_sent &= unsafe { send_inputs(batch) };
        batch.clear();
    }
}

/// The Windows `SendInput` injector behind the platform-neutral
/// [`InputInjector`] seam.
pub struct SendInputInjector;

impl SendInputInjector {
    pub fn new() -> Self {
        Self
    }
}

/// The single mouse `INPUT` for a movement/button/scroll event, or `None`
/// when the event needs no OS input (zero move/scroll, or text — handled
/// by `inject_text`).
fn mouse_input(event: &InputEvent) -> Option<WinInput> {
    let mut input = WinInput::mouse();
    match event {
        InputEvent::MoveRelative { dx, dy } => {
            if *dx == 0 && *dy == 0 {
                return None;
            }
            input.payload.mouse.dx = *dx;
            input.payload.mouse.dy = *dy;
            input.payload.mouse.dw_flags = MOUSEEVENTF_MOVE;
        }
        InputEvent::Button { button, down } => {
            input.payload.mouse.dw_flags = match (button, down) {
                (MouseButton::Left, true) => MOUSEEVENTF_LEFTDOWN,
                (MouseButton::Left, false) => MOUSEEVENTF_LEFTUP,
                (MouseButton::Right, true) => MOUSEEVENTF_RIGHTDOWN,
                (MouseButton::Right, false) => MOUSEEVENTF_RIGHTUP,
            };
        }
        InputEvent::Scroll { dy } => {
            if *dy == 0 {
                return None;
            }
            // The wheel amount is a signed value carried in mouseData;
            // one notch is WHEEL_DELTA (120), positive scrolls up.
            input.payload.mouse.mouse_data = *dy as u32;
            input.payload.mouse.dw_flags = MOUSEEVENTF_WHEEL;
        }
        // Text and special keys are keyboard inputs, handled by
        // `inject_text` / the `Key` arm of `inject`.
        InputEvent::Text { .. } | InputEvent::Key { .. } => return None,
    }
    Some(input)
}

impl InputInjector for SendInputInjector {
    fn inject(&self, event: InputEvent) {
        match &event {
            InputEvent::Text {
                text,
                delete_before,
            } => {
                self.inject_text(text, *delete_before);
            }
            InputEvent::Key { key, down } => {
                let (vk, extended) = virtual_key(*key);
                let mut flags = if extended { KEYEVENTF_EXTENDEDKEY } else { 0 };
                if !*down {
                    flags |= KEYEVENTF_KEYUP;
                }
                self.send_one(&event, WinInput::keyboard(vk, 0, flags));
            }
            _ => {
                if let Some(input) = mouse_input(&event) {
                    self.send_one(&event, input);
                }
            }
        }
    }
}

impl SendInputInjector {
    /// One OS input; a rejection is logged generically — a user-level agent
    /// cannot reach elevated windows (ADR-0002), and `InputEvent`'s Debug
    /// redacts typed text (SPEC section 12).
    fn send_one(&self, event: &InputEvent, input: WinInput) {
        // SAFETY: `input` is a plain, fully-initialised Win32 INPUT struct;
        // SendInput only reads it.
        if !unsafe { send_input(input) } {
            eprintln!("SendInput rejected {event:?} (user level cannot inject into elevated windows)");
        }
    }
}

/// Inputs per `SendInput` batch; batches flush only at character
/// boundaries, so a surrogate pair is never split across calls.
const TEXT_BATCH_INPUTS: usize = 256;

impl SendInputInjector {
    /// FR-07: replay a local deletion as Backspace presses, then type the
    /// inserted text as UTF-16 code units with `KEYEVENTF_UNICODE`, in
    /// batches per `SendInput` call (an emoji's surrogate pair travels in
    /// the same call). Failures log generically — typed text is never
    /// logged (SPEC §12).
    fn inject_text(&self, text: &str, delete_before: u32) {
        let mut all_sent = true;
        let mut batch: Vec<WinInput> = Vec::with_capacity(TEXT_BATCH_INPUTS);
        for _ in 0..delete_before {
            batch.push(WinInput::keyboard(VK_BACKSPACE, 0, 0));
            batch.push(WinInput::keyboard(VK_BACKSPACE, 0, KEYEVENTF_KEYUP));
            if batch.len() >= TEXT_BATCH_INPUTS {
                flush_batch(&mut batch, &mut all_sent);
            }
        }
        for ch in text.chars() {
            let mut buf = [0u16; 2];
            for unit in ch.encode_utf16(&mut buf) {
                let unit = *unit;
                batch.push(WinInput::keyboard(0, unit, KEYEVENTF_UNICODE));
                batch.push(WinInput::keyboard(
                    0,
                    unit,
                    KEYEVENTF_UNICODE | KEYEVENTF_KEYUP,
                ));
            }
            if batch.len() >= TEXT_BATCH_INPUTS {
                flush_batch(&mut batch, &mut all_sent);
            }
        }
        flush_batch(&mut batch, &mut all_sent);
        if !all_sent {
            eprintln!("SendInput rejected text input (user level cannot inject into elevated windows)");
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_fr08_key_maps_to_its_virtual_key_code() {
        use crate::injector::SpecialKey;

        // Independently known Win32 virtual-key codes (VK_*).
        let expected = [
            (SpecialKey::Escape, 0x1B, false),
            (SpecialKey::Tab, 0x09, false),
            (SpecialKey::Enter, 0x0D, false),
            (SpecialKey::Backspace, 0x08, false),
            (SpecialKey::Delete, 0x2E, true),
            (SpecialKey::Home, 0x24, true),
            (SpecialKey::End, 0x23, true),
            (SpecialKey::PageUp, 0x21, true),
            (SpecialKey::PageDown, 0x22, true),
            (SpecialKey::ArrowUp, 0x26, true),
            (SpecialKey::ArrowDown, 0x28, true),
            (SpecialKey::ArrowLeft, 0x25, true),
            (SpecialKey::ArrowRight, 0x27, true),
        ];
        for (key, vk, extended) in expected {
            assert_eq!(virtual_key(key), (vk, extended), "VK code for {key:?}");
        }
    }

    #[test]
    fn win_input_layout_matches_the_win32_input_struct() {
        // `cbSize` must be sizeof(INPUT): 4 (kind) + 4 padding + the
        // 32-byte MOUSEINPUT union member on 64-bit Windows. KEYBDINPUT
        // (24 bytes) fits inside the same union.
        assert_eq!(std::mem::size_of::<WinInput>(), 40);
        assert_eq!(std::mem::size_of::<MouseInput>(), 32);
        assert_eq!(std::mem::size_of::<KeyboardInput>(), 24);
        assert!(std::mem::size_of::<KeyboardInput>() <= std::mem::size_of::<MouseInput>());
    }

}