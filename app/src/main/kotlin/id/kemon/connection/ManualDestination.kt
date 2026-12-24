package id.kemon.connection

import id.kemon.pairing.PairedDevice
import java.net.InetSocketAddress
import java.net.Socket

/** Where a validated manual address routes after Connect (UX-SPEC A3, Q12/Q16). */
enum class ManualDestination { Touchpad, Pairing }

/**
 * Pure routing seam for the A3 exit (issue #19): a manual connect to an
 * already-paired PC goes to Touchpad (and the caller connects via the state
 * ticket's explicit Connect API); an unpaired address goes to Pairing. The
 * match is the cached host:port of a Paired Device — the same address
 * identity discovery and reconnect use. (A paired PC whose cached address
 * went stale is re-matched by certificate fingerprint at Connect time in
 * the pairing ticket's flows, not here.)
 */
object ManualDestinationRouter {
    fun route(pc: ManualPc, pairedDevices: List<PairedDevice>): ManualDestination {
        val paired = pairedDevices.any {
            it.host == pc.host && it.port == pc.port
        }
        return if (paired) ManualDestination.Touchpad else ManualDestination.Pairing
    }
}

/**
 * A3 reachability probe (issue #19): a plain TCP connect tells whether
 * anything listens at the typed address, so an unreachable target can show
 * check-IP/port/firewall guidance instead of a generic pairing error.
 * Kept in the connection layer; the UI calls it off the main thread.
 */
object ManualAddressProbe {
    fun isReachable(pc: ManualPc, timeoutMs: Int = DEFAULT_TIMEOUT_MS): Boolean =
        runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(pc.host, pc.port), timeoutMs)
            }
            true
        }.getOrDefault(false)

    const val DEFAULT_TIMEOUT_MS = 3_000
}
