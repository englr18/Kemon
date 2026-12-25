package id.kemon.session

import id.kemon.pairing.PairedDevice

/** What the Phone does when a Session ends by preemption/revocation (issue #24). */
enum class SessionEndPlan {
    /** Ordinary drop: stay Reconnecting, keep auto-retrying indefinitely. */
    Retry,

    /** Preemption: Disconnected(preempted) + suppression; entry untouched. */
    Suppressed,

    /** Revocation (connected or offline): entry removed, Pairing removed shown. */
    Removed,
}

/** The plan plus the disconnected reason the service publishes. */
data class SessionEndDecision(
    val plan: SessionEndPlan,
    val reason: DisconnectedReason? = null,
) {
    val removeEntry: Boolean get() = plan == SessionEndPlan.Removed
    val suppressAutoReconnect: Boolean get() = plan == SessionEndPlan.Suppressed
}

/**
 * The transient Pair-again route kept after entry deletion (issue #24,
 * review fix 2): host/port/name for the Pairing flow, never a Paired entry.
 * Without a cached address the flow re-discovers the PC instead.
 */
sealed interface RevokedPairingRoute {
    data class Direct(val host: String, val port: Int, val pcName: String?) : RevokedPairingRoute
    data object PairAgainViaDiscovery : RevokedPairingRoute

    companion object {
        fun forDevice(device: PairedDevice): RevokedPairingRoute {
            val host = device.host
            val port = device.port
            return if (host != null && port != null) {
                Direct(host, port, device.displayName)
            } else {
                PairAgainViaDiscovery
            }
        }
    }
}

/**
 * Issue #24 (UX-SPEC section 8 F4, Q3/Q21, review fixes 1+2): the pure
 * decision for how a Session ended. Connected (heartbeat) and offline
 * (resume refusal) paths reach the same end states here: an ordinary drop
 * retries; preemption suppresses (never steals back); revocation removes.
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

    /** The offline counterpart of [plan]: the round's refused outcome. */
    fun planRefusal(refusedNotPaired: Boolean): SessionEndDecision =
        if (refusedNotPaired) {
            SessionEndDecision(SessionEndPlan.Removed, DisconnectedReason.Revoked)
        } else {
            SessionEndDecision(SessionEndPlan.Retry)
        }

    /**
     * Cold-start display reason (issue #24 AC4): the persisted preemption
     * reason a relaunched Phone shows on Devices — the service never starts
     * on that path, so the launcher/UI read it straight from suppression.
     */
    fun coldReason(persistedReason: DisconnectedReason?, suppressed: Boolean): DisconnectedReason? =
        if (suppressed) persistedReason else null
}
