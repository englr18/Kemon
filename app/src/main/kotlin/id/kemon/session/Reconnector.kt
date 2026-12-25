package id.kemon.session

import id.kemon.discovery.DiscoveredPc
import id.kemon.pairing.PairedDevice

/** The result of a whole reconnect attempt (FR-04). */
sealed interface ReconnectResult {
    /** The Session is open; [sessionHost]/[sessionPort] are the winning address. */
    data class Connected(
        val session: ControlSession,
        val sessionHost: String?,
        val sessionPort: Int?,
    ) : ReconnectResult

    /** Machine-readable reasons: unreachable, wrong-pc, rejected:<reason>, budget-exhausted. */
    data class Failed(val reason: String) : ReconnectResult

    /**
     * Issue #24 (Q21): the expected PC itself refused with `not-paired` —
     * this Phone's Paired Device was revoked there. The round aborts
     * immediately (no further candidate can rescue the entry) and the caller
     * removes the entry, stopping auto-reconnect for it.
     */
    data object Revoked : ReconnectResult
}

/**
 * FR-04: reconnects to a Paired PC without opening a Pairing Attempt on
 * either path.
 *
 * 1. The cached last-known address of the Paired Device is targeted first.
 * 2. On failure, the PC is re-resolved through mDNS/DNS-SD and the candidates
 *    are tried in order; each candidate is verified against the paired
 *    certificate by [SessionClient] before any `resume` is sent.
 *
 * The whole flow owns a five-second budget from the caller's clock; every
 * candidate gets `min(remaining, [ATTEMPT_BUDGET_MS])` so no single
 * unreachable address can eat the budget.
 */
class Reconnector(
    private val resolve: suspend () -> List<DiscoveredPc>,
    private val open: suspend (host: String, port: Int, budgetMs: Long) -> OpenOutcome,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    suspend fun reconnect(device: PairedDevice): ReconnectResult {
        val deadline = clock() + BUDGET_MS
        var lastReason: String? = null

        // Cached last-known address first.
        val host = device.host
        val port = device.port
        if (host != null && port != null) {
            when (val result = attempt(host, port, deadline)) {
                is ReconnectResult.Connected -> return result
                ReconnectResult.Revoked -> return ReconnectResult.Revoked
                is ReconnectResult.Failed -> lastReason = result.reason
            }
        }

        // mDNS re-resolution fallback; never a new Pairing Attempt.
        if (clock() >= deadline) return ReconnectResult.Failed(lastReason ?: "budget-exhausted")
        val candidates = resolve()
        for (pc in candidates) {
            if (clock() >= deadline) return ReconnectResult.Failed(lastReason ?: "budget-exhausted")
            when (val result = attempt(pc.host, pc.port, deadline)) {
                is ReconnectResult.Connected -> return result
                ReconnectResult.Revoked -> return ReconnectResult.Revoked
                is ReconnectResult.Failed -> lastReason = result.reason
            }
        }
        return ReconnectResult.Failed(lastReason ?: "not-resolved")
    }

    private suspend fun attempt(host: String, port: Int, deadline: Long): ReconnectResult {
        val remaining = (deadline - clock()).coerceAtLeast(0)
        if (remaining <= 0) return ReconnectResult.Failed("budget-exhausted")
        val budget = minOf(remaining, ATTEMPT_BUDGET_MS)
        return when (val outcome = open(host, port, budget)) {
            is OpenOutcome.Connected ->
                ReconnectResult.Connected(outcome.session, host, port)
            OpenOutcome.WrongPc -> ReconnectResult.Failed("wrong-pc")
            // Issue #24 (Q21): only the explicit refusal matched to the
            // expected PC fingerprint (SessionClient already gated it)
            // aborts the round; every other rejection keeps retrying.
            is OpenOutcome.Rejected ->
                if (outcome.reason == HeartbeatOutcome.REASON_NOT_PAIRED) {
                    ReconnectResult.Revoked
                } else {
                    ReconnectResult.Failed("rejected:${outcome.reason}")
                }
            OpenOutcome.Unreachable -> ReconnectResult.Failed("unreachable")
        }
    }

    companion object {
        /** Reconnect completes within five seconds of the app opening (SPEC section 8). */
        const val BUDGET_MS: Long = 5_000
        /** Cap per candidate so one dead address cannot eat the whole budget. */
        const val ATTEMPT_BUDGET_MS: Long = 2_500
    }
}
