package id.kemon.session

import id.kemon.pairing.PairedDevice
import id.kemon.pairing.idHexString

/**
 * Chooses which Paired Device the reconnect loop targets (issue #19 review
 * fix). The loop's default is the last-used Paired Device (FR-04 launch
 * auto-open), but a Paired-row tap or an A3 manual connect to an
 * already-paired PC is an explicit Connect for THAT device
 * (UX-SPEC A2/A3, Q23-correction): tapping a non-last-used Paired row must
 * not open Touchpad attached to whichever PC was used most recently.
 *
 * An explicit target that has left the store (removed in A9) falls back to
 * the last-used default, so a stale intent never dead-ends the loop.
 */
object SessionDevicePicker {
    fun pick(devices: List<PairedDevice>, explicitIdHex: String?): PairedDevice? {
        if (explicitIdHex != null) {
            devices.firstOrNull { it.deviceId.idHexString() == explicitIdHex }
                ?.let { return it }
        }
        return devices.maxByOrNull { it.lastUsedAtMs ?: it.createdAtMs }
    }
}
