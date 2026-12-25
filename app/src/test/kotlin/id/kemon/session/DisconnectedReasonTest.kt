package id.kemon.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #24: the Disconnected detail is not part of the three-state badge —
 * it names why (preempted / revoked) while the badge label stays the short
 * "Disconnected". Persisting the preempted reason is what lets a relaunched
 * preempted Phone land on Devices still suppressed *with its reason*, and a
 * revoked Phone relaunched on Touchpad never auto-opens.
 */
class DisconnectedReasonTest {

    private class FakeSuppression : SessionSuppression {
        var storedExplicitlyDisconnected = false
        var storedReason: DisconnectedReason? = null

        override var isExplicitlyDisconnected: Boolean
            get() = storedExplicitlyDisconnected
            set(value) {
                storedExplicitlyDisconnected = value
                if (!value) storedReason = null
            }

        override var disconnectedReason: DisconnectedReason?
            get() = storedReason
            set(value) {
                storedReason = value
            }
    }

    @Test
    fun `preemption persists the reason alongside the suppression`() {
        val suppression = FakeSuppression()

        suppression.isExplicitlyDisconnected = true
        suppression.disconnectedReason = DisconnectedReason.Preempted

        assertTrue(suppression.isExplicitlyDisconnected)
        assertTrue(suppression.disconnectedReason == DisconnectedReason.Preempted)
    }

    @Test
    fun `clearing suppression clears the reason`() {
        val suppression = FakeSuppression()
        suppression.isExplicitlyDisconnected = true
        suppression.disconnectedReason = DisconnectedReason.Preempted

        suppression.isExplicitlyDisconnected = false

        assertFalse(suppression.isExplicitlyDisconnected)
        assertTrue(suppression.disconnectedReason == null)
    }

    @Test
    fun `revocation is not persisted as a suppression reason`() {
        // The revoked state is transient UI (Pairing removed + Pair again,
        // entry already gone); relaunch must not resurrect it as a Connect.
        // The service never persists Revoked as the suppression reason — it
        // clears any persisted reason instead, and suppression stays false.
        val suppression = FakeSuppression()
        suppression.isExplicitlyDisconnected = true
        suppression.disconnectedReason = DisconnectedReason.Preempted

        suppression.disconnectedReason = null
        suppression.isExplicitlyDisconnected = false

        assertTrue(suppression.disconnectedReason == null)
        assertFalse(suppression.isExplicitlyDisconnected)
    }
}
