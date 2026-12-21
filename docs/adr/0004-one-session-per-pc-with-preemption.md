# One Session per PC, with preemption

SPEC.md section 8 left open whether a PC may run simultaneous Sessions from
more than one Paired Device. For 1.0 we settle it: a PC runs **at most one
live Session**. Opening a Session for a Paired Device **preempts** the
Session already running, if any — the old Session ends, its held keys and
mouse buttons are released, and everything its connection still sends is
rejected.

Preemption — rather than "the first Session wins until it drops" — is what
makes FR-04's automatic reconnect robust. After a Wi-Fi drop the PC may hold
a half-open TCP connection that nobody will close: the Phone's screen went
dark, the network vanished mid-write, and no FIN ever arrived. A first-come
policy would let that zombie Session block the same Phone's reconnect until
a heartbeat timeout eventually fires. With preemption, the Phone's new
Session simply replaces the zombie. Input authority always sits with the
most recently opened Session of a paired Device Identity, so a reconnect
needs no PC-side arbitration and FR-11 revocation stays a single "end the
Session" operation.

Both decisions recorded in SPEC.md section 8 depend on this one: held keys
are released when a Session ends (drop, preemption or revocation), and a
reconnect reuses the Paired Device without a new Pairing Attempt.

## Considered Options

- **First Session wins until it ends**: rejected — a stale half-open Session
  would block its own Phone's reconnect; heartbeat timeouts would need to
  fire before any reconnect succeeds, breaking the five-second target.
- **Simultaneous Sessions from multiple Paired Devices**: rejected — input
  from two devices would interleave (two cursors, racing modifiers), needs
  focus arbitration on every platform, and serves none of the 1.0 users
  (HTPC, presenter, student, sysadmin are all single-operator cases). Revisit
  only with a concrete multi-operator requirement.
