package id.kemon.session

import id.kemon.pairing.PairedDevice
import id.kemon.pairing.idHexString

/** Why a reconnect round ended, as far as entry removal is concerned (issue #24, Q21). */
sealed interface SessionRemovalOutcome {
    /** The expected PC explicitly refused with `not-paired` (fingerprint already gated). */
    data object NotPaired : SessionRemovalOutcome

    /** The PC could not be reached at all — timeout/unreachable never removes. */
    data object Unreachable : SessionRemovalOutcome

    /** A candidate presented a different PC's certificate — not this PC, no removal. */
    data object WrongPc : SessionRemovalOutcome

    /** Any other rejection (paused, no-certificate, …) — not a revocation. */
    data class Rejected(val reason: String) : SessionRemovalOutcome
}

/**
 * The transient Pair-again route kept after entry deletion (issue #24,
 * review fix 2): host/port/name for the Pairing flow, never a Paired entry.
 * Without a cached address the flow re-discovers the PC instead.
 */
sealed interface RevokedPairingRoute {
    data class Direct(val host: String, val port: Int, val pcName: String?) : RevokedPairingRoute
    data object PairAgainViaDiscovery : RevokedPairingRoute
}

/** The removal decision plus where Pair again goes; [endPlan] mirrors the live path. */
data class SessionRemovalPlan(
    val removeEntry: Boolean,
    val reason: DisconnectedReason? = null,
    val removedDeviceIdHex: String? = null,
    val pairAgainRoute: RevokedPairingRoute? = null,
    /** Stop the reconnect loop: true only when no Paired Device remains. */
    val stopLoop: Boolean = false,
    val endPlan: SessionEndPlan = SessionEndPlan.Retry,
)

/**
 * Issue #24 (Q21, review fix 2): the pure decision for a reconnect round's
 * outcome. Removal is strictly on the explicit `not-paired` refusal matched
 * to the expected PC fingerprint — never on unreachable/paused/wrong-PC.
 * Connected and offline paths share this one decision.
 */
object SessionRemovalPlanner {
    fun plan(
        outcome: SessionRemovalOutcome,
        device: PairedDevice,
        remainingDevices: List<PairedDevice>,
    ): SessionRemovalPlan = when (outcome) {
        SessionRemovalOutcome.NotPaired -> SessionRemovalPlan(
            removeEntry = true,
            reason = DisconnectedReason.Revoked,
            removedDeviceIdHex = device.deviceId.idHexString(),
            pairAgainRoute = routeFor(device),
            stopLoop = remainingDevices.isEmpty(),
            endPlan = SessionEndPlan.Removed,
        )
        else -> SessionRemovalPlan(removeEntry = false)
    }

    private fun routeFor(device: PairedDevice): RevokedPairingRoute {
        val host = device.host
        val port = device.port
        return if (host != null && port != null) {
            RevokedPairingRoute.Direct(host, port, device.displayName)
        } else {
            RevokedPairingRoute.PairAgainViaDiscovery
        }
    }
}
