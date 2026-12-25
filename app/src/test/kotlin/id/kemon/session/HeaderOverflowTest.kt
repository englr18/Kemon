package id.kemon.session

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Issue #22 (UX-SPEC section 2 / A7 / A8, Q23 as corrected, Q5): the header
 * overflow that replaces the Settings gear. While Disconnected it offers
 * Connect (the explicit action that also retakes a preempted Session);
 * while Connected or Reconnecting it offers Disconnect — reachable in both
 * modes and while Reconnecting. Settings is always inside the overflow.
 */
class HeaderOverflowTest {

    @Test
    fun `disconnected shows Connect`() {
        assertEquals(
            HeaderOverflowAction.Connect,
            HeaderOverflow.actionFor(SessionStatus.Disconnected),
        )
    }

    @Test
    fun `connected and reconnecting show Disconnect`() {
        assertEquals(
            HeaderOverflowAction.Disconnect,
            HeaderOverflow.actionFor(SessionStatus.Connected),
        )
        assertEquals(
            HeaderOverflowAction.Disconnect,
            HeaderOverflow.actionFor(SessionStatus.Reconnecting),
        )
    }

    @Test
    fun `revoked shows Pair again instead of plain Connect`() {
        // Issue #24 (UX-SPEC section 2, Q21): revoked shows Pairing
        // removed + Pair again INSTEAD OF plain Connect — the overflow
        // must not offer a Connect that silently destroys that surface.
        assertEquals(
            HeaderOverflowAction.PairAgain,
            HeaderOverflow.actionFor(SessionStatus.Disconnected, DisconnectedReason.Revoked),
        )
    }

    @Test
    fun `preempted disconnected still shows Connect to retake`() {
        // Issue #24 AC3: the preempted Phone retakes only explicitly —
        // the overflow Connect (or the Paired-row tap) is that action.
        assertEquals(
            HeaderOverflowAction.Connect,
            HeaderOverflow.actionFor(SessionStatus.Disconnected, DisconnectedReason.Preempted),
        )
    }
}
