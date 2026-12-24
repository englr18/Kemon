package id.kemon.connection

import id.kemon.pairing.PairedDevice

/** Where a validated manual address routes after Connect (UX-SPEC A3, Q12/Q16). */
sealed interface ManualTarget {
    /** Already paired: open the Touchpad, never Pairing. */
    data class Touchpad(val device: PairedDevice) : ManualTarget

    /** Unpaired: enter the Pairing flow for this address. */
    data class Pairing(val pc: ManualPc) : ManualTarget
}

/**
 * Pure routing seam for the A3 exit (issue #19): a manual connect to an
 * already-paired PC goes to Touchpad (and the caller connects via the state
 * ticket's explicit Connect API); an unpaired target goes to Pairing. The
 * match is the cached host:port of a Paired Device — the same address
 * identity discovery and reconnect use.
 */
object ManualTargetRouter {
    fun route(pc: ManualPc, pairedDevices: List<PairedDevice>): ManualTarget {
        val device = pairedDevices.firstOrNull {
            it.host == pc.host && it.port == pc.port
        }
        return if (device != null) ManualTarget.Touchpad(device) else ManualTarget.Pairing(pc)
    }
}
