//! FR-04 Session lifecycle for the PC side: the single live Session bound
//! to one Paired Device, its held input, and release on loss (ADR-0004).
//!
//! The Phone opens a Session with `resume`; the PC never opens one on its
//! own. Held keys and mouse buttons belong to the Session, so ending it —
//! by drop, preemption or revocation — releases them (SPEC section 8).

use std::collections::BTreeSet;

/// Identifies one connection's Session. Only the connection that opened the
/// active Session can end it, so a preempted connection's cleanup is a
/// no-op even after the same Phone reconnected with a fresh Session.
pub type SessionToken = u64;

/// Inputs currently held down within one Session: keys and mouse buttons.
/// FR-05/FR-09 will press and release them through the injector; the
/// tracking lives here so that losing the connection releases everything.
#[derive(Debug, Default, Clone, PartialEq, Eq)]
pub struct HeldInput {
    held: BTreeSet<u32>,
}

impl HeldInput {
    /// True when the input was not held before; a repeat press changes nothing.
    pub fn press(&mut self, input: u32) -> bool {
        self.held.insert(input)
    }

    /// True when the input was held and is now released.
    pub fn release(&mut self, input: u32) -> bool {
        self.held.remove(&input)
    }

    /// Release everything; returns the inputs that were held.
    pub fn release_all(&mut self) -> Vec<u32> {
        std::mem::take(&mut self.held).into_iter().collect()
    }

    pub fn is_held(&self, input: u32) -> bool {
        self.held.contains(&input)
    }

    pub fn is_empty(&self) -> bool {
        self.held.is_empty()
    }

    pub fn len(&self) -> usize {
        self.held.len()
    }
}

/// The one live Session (ADR-0004): at most one per PC, bound to the Device
/// Identity of its Paired Device. It owns the FR-05 movement acceptance
/// window: a fresh random `movement_epoch` per Session, and the highest
/// sequence number already accepted within that epoch.
#[derive(Debug, Clone)]
pub struct ActiveSession {
    pub token: SessionToken,
    pub device_id: [u8; 32],
    pub movement_epoch: u64,
    highest_seq: Option<u64>,
    pub held: HeldInput,
}

impl ActiveSession {
    pub fn movement_epoch(&self) -> u64 {
        self.movement_epoch
    }

    /// FR-05 movement acceptance rules. True only for a datagram from this
    /// Session's own Paired Device (`device_id`), carrying this Session's
    /// `epoch`, whose `seq` is strictly newer than anything already accepted
    /// (rule 3 in docs/protocol/pairing.md). Replayed, out-of-order and stale
    /// datagrams are discarded, never queued or replayed; the window resets
    /// with the fresh epoch of each new Session.
    pub fn accept_movement(&mut self, device_id: &[u8; 32], epoch: u64, seq: u64) -> bool {
        if &self.device_id != device_id || self.movement_epoch != epoch {
            return false;
        }
        match self.highest_seq {
            None => {
                self.highest_seq = Some(seq);
                true
            }
            Some(highest) if seq > highest => {
                self.highest_seq = Some(seq);
                true
            }
            _ => false,
        }
    }
}

/// At most one live Session per PC. A new Session **preempts** the running
/// one: the old one ends and its held input is released, which is what lets
/// a Phone reconnect past the PC's own half-open connection after a Wi-Fi
/// drop without waiting for any timeout.
#[derive(Debug, Default)]
pub struct SingleSession {
    active: Option<ActiveSession>,
    next_token: SessionToken,
}

impl SingleSession {
    /// Open the Session for `device_id` with the fresh movement `epoch`
    /// generated for it, preempting the running Session if any. Returns the
    /// fresh token (owned by this connection) and the inputs released from
    /// the preempted Session.
    pub fn open(&mut self, device_id: [u8; 32], movement_epoch: u64) -> (SessionToken, Vec<u32>) {
        let released = self
            .active
            .take()
            .map(|mut session| session.held.release_all())
            .unwrap_or_default();
        self.next_token += 1;
        let token = self.next_token;
        self.active = Some(ActiveSession {
            token,
            device_id,
            movement_epoch,
            highest_seq: None,
            held: HeldInput::default(),
        });
        (token, released)
    }

    pub fn active(&self) -> Option<&ActiveSession> {
        self.active.as_ref()
    }

    /// Mutable access for the FR-05 movement acceptance rules, which update
    /// the highest sequence number inside the live Session.
    pub fn active_mut(&mut self) -> Option<&mut ActiveSession> {
        self.active.as_mut()
    }

    /// True while the Session opened with `token` is still the running one.
    pub fn is_open(&self, token: SessionToken) -> bool {
        self.active.as_ref().is_some_and(|session| session.token == token)
    }

    /// End the Session opened with `token`. A connection whose Session was
    /// preempted ends nothing. Returns the released inputs.
    pub fn end(&mut self, token: SessionToken) -> Vec<u32> {
        if self.is_open(token) {
            self.active
                .take()
                .map(|mut session| session.held.release_all())
                .unwrap_or_default()
        } else {
            Vec::new()
        }
    }

    /// End whichever Session runs. Revocation path (FR-11).
    pub fn end_any(&mut self) -> Vec<u32> {
        self.active
            .take()
            .map(|mut session| session.held.release_all())
            .unwrap_or_default()
    }

    /// FR-11: end a Session owned by `device_id` (by Device Identity, never
    /// by Display Name). A Session of a different Paired Device keeps
    /// running; its token may belong to a connection this PC has already
    /// forgotten, so the identity — not the token — is the revocation key.
    /// Returns the released inputs, empty when nothing of this device ran.
    pub fn end_for_device(&mut self, device_id: &[u8; 32]) -> Vec<u32> {
        match self.active.as_ref() {
            Some(session) if &session.device_id == device_id => self
                .active
                .take()
                .map(|mut session| session.held.release_all())
                .unwrap_or_default(),
            _ => Vec::new(),
        }
    }

    /// Hold `input` down inside the Session opened with `token`; false when
    /// that Session no longer runs (its input must stop).
    pub fn hold(&mut self, token: SessionToken, input: u32) -> bool {
        match self.active.as_mut() {
            Some(session) if session.token == token => session.held.press(input),
            _ => false,
        }
    }

    /// Release `input` inside the Session opened with `token`.
    pub fn release(&mut self, token: SessionToken, input: u32) -> bool {
        match self.active.as_mut() {
            Some(session) if session.token == token => session.held.release(input),
            _ => false,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const PHONE_A: [u8; 32] = [1; 32];
    const PHONE_B: [u8; 32] = [2; 32];
    const EPOCH_A: u64 = 11;
    const EPOCH_B: u64 = 22;

    #[test]
    fn held_input_tracks_presses_releases_and_deduplicates() {
        let mut held = HeldInput::default();
        assert!(held.is_empty());

        assert!(held.press(7));
        assert!(!held.press(7), "a repeat press changes nothing");
        assert!(held.press(8));
        assert_eq!(held.len(), 2);
        assert!(held.is_held(7));

        assert!(held.release(7));
        assert!(!held.release(7));
        assert!(!held.is_held(7));
        assert_eq!(held.len(), 1);
    }

    #[test]
    fn release_all_frees_everything_once() {
        let mut held = HeldInput::default();
        held.press(1);
        held.press(2);
        held.press(3);

        assert_eq!(held.release_all(), vec![1, 2, 3]);
        assert!(held.is_empty());
        assert_eq!(held.release_all(), Vec::<u32>::new());
    }

    #[test]
    fn opening_a_session_preempts_and_releases_the_running_one() {
        let mut sessions = SingleSession::default();
        let (token_a, released) = sessions.open(PHONE_A, EPOCH_A);
        assert!(released.is_empty());
        sessions.hold(token_a, 7);

        let (token_b, released) = sessions.open(PHONE_B, EPOCH_B);
        // The new Session starts with no held state of its own, and the
        // preempted one's input was released, not carried over.
        assert_eq!(released, vec![7]);
        assert_ne!(token_a, token_b);
        assert!(!sessions.is_open(token_a));
        assert!(sessions.is_open(token_b));
        assert_eq!(sessions.active().expect("active session").device_id, PHONE_B);
    }

    #[test]
    fn only_the_connection_that_opened_the_session_ends_it() {
        let mut sessions = SingleSession::default();
        let (token_a, _) = sessions.open(PHONE_A, EPOCH_A);
        let (token_b, _) = sessions.open(PHONE_B, EPOCH_B);
        sessions.hold(token_b, 5);

        // The preempted connection drops; the live Session must survive.
        assert_eq!(sessions.end(token_a), Vec::<u32>::new());
        assert!(sessions.is_open(token_b));

        // The owning connection drops; its held input is released.
        assert_eq!(sessions.end(token_b), vec![5]);
        assert!(sessions.active().is_none());
    }

    #[test]
    fn end_any_ends_whichever_session_runs_for_revocation() {
        let mut sessions = SingleSession::default();
        let (token, _) = sessions.open(PHONE_A, EPOCH_A);
        sessions.hold(token, 3);

        assert_eq!(sessions.end_any(), vec![3]);
        assert!(sessions.active().is_none());
        assert_eq!(sessions.end_any(), Vec::<u32>::new());
    }

    #[test]
    fn a_preempted_session_can_hold_nothing() {
        let mut sessions = SingleSession::default();
        let (token_a, _) = sessions.open(PHONE_A, EPOCH_A);
        let (_, _) = sessions.open(PHONE_B, EPOCH_B);

        assert!(!sessions.hold(token_a, 9));
        assert!(!sessions.release(token_a, 9));
    }

    #[test]
    fn end_for_device_ends_only_that_devices_session() {
        // FR-11: revoking a stale same-named Phone must not disturb the
        // live Session of a different identity with the same Display Name.
        let mut sessions = SingleSession::default();
        let (token_b, _) = sessions.open(PHONE_B, EPOCH_B);
        sessions.hold(token_b, 9);

        assert_eq!(sessions.end_for_device(&PHONE_A), Vec::<u32>::new());
        assert!(sessions.is_open(token_b));

        assert_eq!(sessions.end_for_device(&PHONE_B), vec![9]);
        assert!(sessions.active().is_none());
    }

    #[test]
    fn tokens_are_never_reused_and_zero_is_not_a_session() {
        let mut sessions = SingleSession::default();
        let (first, _) = sessions.open(PHONE_A, EPOCH_A);
        let (second, _) = sessions.open(PHONE_A, EPOCH_A);
        assert_ne!(first, second);
        assert!(!sessions.is_open(0));
    }

    #[test]
    fn movement_is_accepted_only_from_the_owning_device_in_seq_order() {
        let mut sessions = SingleSession::default();
        let (_, _) = sessions.open(PHONE_A, EPOCH_A);
        let active = sessions.active_mut().expect("session");

        // Wrong device or wrong epoch: discarded before the sequence check.
        assert!(!active.accept_movement(&PHONE_B, EPOCH_A, 0));
        assert!(!active.accept_movement(&PHONE_A, EPOCH_B, 0));

        // Strictly increasing within the epoch.
        assert!(active.accept_movement(&PHONE_A, EPOCH_A, 3), "first seq accepted");
        assert!(!active.accept_movement(&PHONE_A, EPOCH_A, 3), "replayed seq discarded");
        assert!(!active.accept_movement(&PHONE_A, EPOCH_A, 2), "out-of-order seq discarded");
        assert!(active.accept_movement(&PHONE_A, EPOCH_A, 4), "newer seq accepted");
    }

    #[test]
    fn a_fresh_session_epoch_resets_the_sequence_window() {
        let mut sessions = SingleSession::default();
        let (_, _) = sessions.open(PHONE_A, EPOCH_A);
        sessions.active_mut().unwrap().accept_movement(&PHONE_A, EPOCH_A, 500);

        // The same Phone reconnects: preemption mints a fresh epoch, so the
        // old session's in-flight datagrams (epoch EPOCH_A) are now stale...
        let (_, _) = sessions.open(PHONE_A, EPOCH_B);
        let active = sessions.active_mut().expect("fresh session");
        assert!(!active.accept_movement(&PHONE_A, EPOCH_A, 501), "old epoch is stale");
        // ...and the fresh epoch starts its sequence window from scratch.
        assert!(active.accept_movement(&PHONE_A, EPOCH_B, 0));
    }
}
