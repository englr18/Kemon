package id.kemon.session

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * UX-SPEC section 2 (Q3): exactly three visible states on the Phone.
 * There is no separate Waiting state and no terminal timeout — a PC that
 * stays unreachable keeps the single yellow Reconnecting state indefinitely.
 */
class SessionStatusTest {
    @Test
    fun `exactly three visible states exist`() {
        assertEquals(
            setOf(SessionStatus.Connected, SessionStatus.Reconnecting, SessionStatus.Disconnected),
            SessionStatus.entries.toSet(),
        )
    }
}
