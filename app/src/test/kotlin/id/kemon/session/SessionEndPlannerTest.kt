package id.kemon.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #24 (UX-SPEC section 8 F4, Q3/Q21, review fixes 1+2): what a live
 * Session's heartbeat ending does to the Phone. / Preemption and revocation
 * while connected must reach the same end states as their offline
 * counterparts — never a reconnect loop — while an ordinary drop keeps
 * auto-retrying in Reconnecting.
 */
class SessionEndPlannerTest {

    @Test
    fun `an ordinary drop keeps auto-retrying`() {
        val decision = SessionEndPlanner.plan(HeartbeatOutcome.Dead)

        assertEquals(SessionEndPlan.Retry, decision.plan)
        assertFalse(decision.removeEntry)
        assertFalse(decision.suppressAutoReconnect)
    }

    @Test
    fun `preemption suppresses auto-reconnect and keeps the entry`() {
        // Issue #24 AC3: Phone B preempts Phone A → A enters
        // Disconnected(preempted), stays out of auto-reconnect/auto-open
        // until an explicit Connect, the Paired entry unaffected.
        val decision = SessionEndPlanner.plan(HeartbeatOutcome.Preempted)

        assertEquals(SessionEndPlan.Suppressed, decision.plan)
        assertEquals(DisconnectedReason.Preempted, decision.reason)
        assertTrue(decision.suppressAutoReconnect)
        assertFalse(decision.removeEntry)
    }

    @Test
    fun `revocation while connected removes the entry`() {
        // Issue #24 AC1 / review fix 2: the heartbeat refusal reaches the
        // same end state as the offline resume refusal — entry removed,
        // Pairing removed shown, no reconnect loop.
        val decision = SessionEndPlanner.plan(HeartbeatOutcome.Revoked)

        assertEquals(SessionEndPlan.Removed, decision.plan)
        assertEquals(DisconnectedReason.Revoked, decision.reason)
        assertTrue(decision.removeEntry)
        assertFalse(decision.suppressAutoReconnect)
    }

    @Test
    fun `the offline refusal reaches the same removed end state`() {
        // Issue #24 AC2: connected and offline paths are identical.
        val decision = SessionEndPlanner.planRefusal(refusedNotPaired = true)

        assertEquals(SessionEndPlan.Removed, decision.plan)
        assertEquals(DisconnectedReason.Revoked, decision.reason)
        assertTrue(decision.removeEntry)
    }

    @Test
    fun `a relaunched preempted phone keeps its reason on devices`() {
        // Issue #24 AC4: cold relaunch never starts the service, so the
        // persisted reason is what Devices shows — still suppressed.
        assertEquals(
            DisconnectedReason.Preempted,
            SessionEndPlanner.coldReason(DisconnectedReason.Preempted, suppressed = true),
        )
        assertEquals(
            null,
            SessionEndPlanner.coldReason(DisconnectedReason.Preempted, suppressed = false),
        )
    }
}
