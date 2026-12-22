//! Windows 10/11 injection slice: `SendInput` at user level (SPEC section 7,
//! ADR-0002). The agent runs as a normal user, so elevated windows and UAC
//! prompts cannot receive synthetic input; a privileged service is 1.1.
//!
//! `SendInput` is reached through raw FFI so the agent stays free of a
//! windows-sys dependency; the structs below reproduce the exact Win32
//! `INPUT`/`MOUSEINPUT` layout used for mouse-only injection.

use crate::injector::{InputEvent, InputInjector, MouseButton};

const INPUT_MOUSE: u32 = 0;

const MOUSEEVENTF_MOVE: u32 = 0x0001;
const MOUSEEVENTF_LEFTDOWN: u32 = 0x0002;
const MOUSEEVENTF_LEFTUP: u32 = 0x0004;
const MOUSEEVENTF_RIGHTDOWN: u32 = 0x0008;
const MOUSEEVENTF_RIGHTUP: u32 = 0x0010;
const MOUSEEVENTF_WHEEL: u32 = 0x0800;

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

/// Win32 `INPUT` with the union fixed to its largest member (`MOUSEINPUT`);
/// the layout matches what `SendInput` expects for mouse input.
#[repr(C)]
#[derive(Clone, Copy)]
struct WinInput {
    kind: u32,
    mouse: MouseInput,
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

impl Default for WinInput {
    fn default() -> Self {
        Self {
            kind: INPUT_MOUSE,
            mouse: MouseInput::default(),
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

/// The Windows `SendInput` injector behind the platform-neutral
/// [`InputInjector`] seam.
pub struct SendInputInjector;

impl SendInputInjector {
    pub fn new() -> Self {
        Self
    }
}

impl InputInjector for SendInputInjector {
    fn inject(&self, event: InputEvent) {
        let mut input = WinInput::default();
        match event {
            InputEvent::MoveRelative { dx, dy } => {
                if dx == 0 && dy == 0 {
                    return;
                }
                input.mouse.dx = dx;
                input.mouse.dy = dy;
                input.mouse.dw_flags = MOUSEEVENTF_MOVE;
            }
            InputEvent::Button { button, down } => {
                input.mouse.dw_flags = match (button, down) {
                    (MouseButton::Left, true) => MOUSEEVENTF_LEFTDOWN,
                    (MouseButton::Left, false) => MOUSEEVENTF_LEFTUP,
                    (MouseButton::Right, true) => MOUSEEVENTF_RIGHTDOWN,
                    (MouseButton::Right, false) => MOUSEEVENTF_RIGHTUP,
                };
            }
            InputEvent::Scroll { dy } => {
                if dy == 0 {
                    return;
                }
                // The wheel amount is a signed value carried in mouseData;
                // one notch is WHEEL_DELTA (120), positive scrolls up.
                input.mouse.mouse_data = dy as u32;
                input.mouse.dw_flags = MOUSEEVENTF_WHEEL;
            }
        }
        // SAFETY: see `send_input`.
        if !unsafe { send_input(input) } {
            // A user-level agent cannot reach elevated windows (ADR-0002).
            eprintln!("SendInput rejected {event:?} (user level cannot inject into elevated windows)");
        }
    }
}