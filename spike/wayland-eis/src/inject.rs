//! The injection sequence used by the spike, expressed as data so it can be
//! verified without a running compositor. The EIS/EI calls in `main` are a
//! direct translation of these steps.

/// evdev button codes from `linux/input-event-codes.h` (EI uses the same codes).
pub const BTN_LEFT: u32 = 0x110;

#[derive(Debug, Clone, Copy, PartialEq)]
pub enum Step {
    /// Begin one emulation transaction (`ei_device.start_emulating`).
    StartEmulating,
    /// Relative pointer motion in logical pixels (`ei_pointer.motion_relative`).
    Motion { dx: f32, dy: f32 },
    /// Button state change (`ei_button.button`).
    Button { code: u32, press: bool },
    /// Close the current frame (`ei_device.frame`).
    Frame,
    /// End the emulation transaction (`ei_device.stop_emulating`).
    StopEmulating,
}

/// Build a movement-then-click sequence.
///
/// `motion_frames` frames are sent horizontally and `motion_frames` vertically,
/// followed by a left press and release in separate frames. Keeping each state
/// change in its own frame is required by the EI protocol and makes the click
/// observable to the compositor.
pub fn plan(motion_frames: usize, delta: f32) -> Vec<Step> {
    let mut steps = vec![Step::StartEmulating];
    for _ in 0..motion_frames {
        steps.push(Step::Motion { dx: delta, dy: 0.0 });
        steps.push(Step::Frame);
    }
    for _ in 0..motion_frames {
        steps.push(Step::Motion { dx: 0.0, dy: delta });
        steps.push(Step::Frame);
    }
    steps.push(Step::Button {
        code: BTN_LEFT,
        press: true,
    });
    steps.push(Step::Frame);
    steps.push(Step::Button {
        code: BTN_LEFT,
        press: false,
    });
    steps.push(Step::Frame);
    steps.push(Step::StopEmulating);
    steps
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sequence_is_bounded_by_one_emulation_transaction() {
        let steps = plan(3, 10.0);
        assert_eq!(steps.first(), Some(&Step::StartEmulating));
        assert_eq!(steps.last(), Some(&Step::StopEmulating));
        assert_eq!(
            steps.iter().filter(|s| **s == Step::StartEmulating).count(),
            1
        );
        assert_eq!(
            steps.iter().filter(|s| **s == Step::StopEmulating).count(),
            1
        );
    }

    #[test]
    fn every_state_change_is_followed_by_a_frame() {
        let steps = plan(3, 10.0);
        for pair in steps.windows(2) {
            match pair[0] {
                Step::Motion { .. } | Step::Button { .. } => {
                    assert_eq!(pair[1], Step::Frame, "state changes must be framed");
                }
                _ => {}
            }
        }
    }

    #[test]
    fn motion_is_relative_and_non_zero() {
        let steps = plan(3, 10.0);
        let motions: Vec<(f32, f32)> = steps
            .iter()
            .filter_map(|s| match s {
                Step::Motion { dx, dy } => Some((*dx, *dy)),
                _ => None,
            })
            .collect();
        assert_eq!(motions.len(), 6);
        assert!(motions.iter().all(|(dx, dy)| *dx != 0.0 || *dy != 0.0));
        assert!(motions.iter().all(|(dx, dy)| *dx == 0.0 || *dy == 0.0));
    }

    #[test]
    fn click_press_and_release_are_separate_frames() {
        let steps = plan(3, 10.0);
        let buttons: Vec<(u32, bool)> = steps
            .iter()
            .filter_map(|s| match s {
                Step::Button { code, press } => Some((*code, *press)),
                _ => None,
            })
            .collect();
        assert_eq!(buttons, vec![(BTN_LEFT, true), (BTN_LEFT, false)]);

        let press = steps
            .iter()
            .position(|s| {
                *s == Step::Button {
                    code: BTN_LEFT,
                    press: true,
                }
            })
            .unwrap();
        let release = steps
            .iter()
            .position(|s| {
                *s == Step::Button {
                    code: BTN_LEFT,
                    press: false,
                }
            })
            .unwrap();
        assert_eq!(steps[press + 1], Step::Frame);
        assert_eq!(steps[release + 1], Step::Frame);
        assert!(press < release);
    }
}
