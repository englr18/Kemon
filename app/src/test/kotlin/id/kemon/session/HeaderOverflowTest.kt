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
}
