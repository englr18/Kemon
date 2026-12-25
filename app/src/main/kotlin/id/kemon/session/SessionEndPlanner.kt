package id.kemon.session

/** What the Phone does when a live Session's heartbeat ends (issue #24). */
enum class SessionEndPlan {
    /** Ordinary drop: stay Reconnecting, keep auto-retrying indefinitely. */
    Retry,

    /** Preemption: Disconnected(preempted) + suppression; entry untouched. */
    Suppressed,

    /** Revocation while connected: entry removed, Pairing removed shown. */
    Removed,
}

/** The plan plus the facts the service/UI act on; one shape for both paths. */
data class SessionEndDecision(
    val plan: SessionEndPlan,
    val reason: DisconnectedReason? = null,
) {
    val removeEntry: Boolean get() = plan == SessionEndPlan.Removed
    val suppressAutoReconnect: Boolean get() = plan == SessionEndPlan.Suppressed
}

operator fun SessionEndPlan.invoke(reason: DisconnectedReason?): SessionEndDecision =
    SessionEndDecision(this, reason)

/**
 * Issue #24 (UX-SPEC section 8 F4, Q3/Q21, review fixes 1+2): the pure
 * decision for a live Session's heartbeat ending. An ordinary drop retries;
 * preemption suppresses (never steals back); revocation while connected
 * reaches the same end state as the offline `not-paired` refusal.
 */
object SessionEndPlanner {
    fun plan(outcome: HeartbeatOutcome): SessionEndDecision = when (outcome) {
        HeartbeatOutcome.Alive -> SessionEndDecision(SessionEndPlan.Retry)
        HeartbeatOutcome.Dead -> SessionEndDecision(SessionEndPlan.Retry)
        HeartbeatOutcome.Preempted ->
            SessionEndDecision(SessionEndPlan.Suppressed, DisconnectedReason.Preempted)
        HeartbeatOutcome.Revoked ->
            SessionEndDecision(SessionEndPlan.Removed, DisconnectedReason.Revoked)
    }
}
