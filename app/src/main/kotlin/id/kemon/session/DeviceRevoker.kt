package id.kemon.session

import id.kemon.pairing.ControlChannel
import id.kemon.pairing.ControlMessage
import id.kemon.pairing.PairedDevice
import id.kemon.pairing.VerificationValue
import id.kemon.pairing.idHexString

/**
 * FR-11: tells the PC to drop this Phone's Paired Device, over a fresh TLS
 * connection authenticated by the Phone's own certificate — the same trust
 * material as Pairing and `resume`, so the PC can only ever revoke the
 * Phone presenting itself. A wrong-PC fingerprint is rejected before the
 * `revoke` is sent, exactly like `resume`.
 */
class DeviceRevoker(private val pairedPcFp: ByteArray) {
    /** True when the PC acknowledged the revocation. The channel is closed either way. */
    fun revoke(channel: ControlChannel): Boolean {
        val peerDer = try {
            channel.peerCertificateDer()
        } catch (_: Exception) {
            channel.close()
            return false
        }
        if (!VerificationValue.fingerprint(peerDer).contentEquals(pairedPcFp)) {
            channel.close()
            return false
        }
        return try {
            channel.send(ControlMessage.Revoke(ControlMessage.PROTOCOL_VERSION))
            val acknowledged = when (val reply = channel.receive()) {
                is ControlMessage.RevokeResult -> reply.reason == null
                else -> false
            }
            channel.close()
            acknowledged
        } catch (_: Exception) {
            channel.close()
            false
        }
    }
}

/** Transport seam for [PairedDevices.revoke]: open a channel or fail. */
fun interface RevokeChannelOpener {
    fun open(host: String, port: Int, timeoutMs: Long): ControlChannel?
}

/**
 * FR-11 management of this Phone's Paired Devices: list, rename, revoke.
 *
 * Revoke is best-effort at the wire and unconditional locally: the PC is
 * told (while reachable) so its entry and Session end immediately, then
 * the local entry is deleted — revoking an unreachable PC still leaves
 * this Phone with no Paired Device to reconnect to. The same PC may be
 * paired again later with a fresh code; revocation is not a ban.
 */
class PairedDevices(
    private val allDevices: () -> List<PairedDevice>,
    private val renameDevice: (deviceId: ByteArray, displayName: String) -> PairedDevice?,
    private val revokeDevice: (deviceId: ByteArray) -> Unit,
    private val notifyPc: (device: PairedDevice) -> Boolean,
) {
    /** Every Paired Device on this Phone, last-used first (created if never used). */
    fun list(): List<PairedDevice> =
        allDevices().sortedWith(
            compareByDescending<PairedDevice> { it.lastUsedAtMs ?: it.createdAtMs }
                .thenBy { it.deviceId.idHex() },
        )

    /**
     * FR-11: rename on this side only; blank names are refused, surrounding
     * whitespace is trimmed, and the Phone-side cap is [MAX_DISPLAY_NAME_LENGTH]
     * characters (UX-SPEC A9/Q18, review fix 9 — the agent enforces the same
     * cap on its side in its own ticket).
     */
    fun rename(deviceId: ByteArray, displayName: String): PairedDevice? {
        val name = displayName.trim()
        if (name.isEmpty() || name.length > MAX_DISPLAY_NAME_LENGTH) return null
        return renameDevice(deviceId, name)
    }

    /**
     * FR-11: revoke [deviceId]. The PC is notified first (best effort —
     * an unreachable PC still leaves no local entry, and its stale entry
     * is the PC-side revoke's job), then the entry is deleted here.
     * Returns true when an entry was removed.
     */
    fun revoke(deviceId: ByteArray): Boolean {
        val device = allDevices().firstOrNull { it.deviceId.contentEquals(deviceId) }
            ?: return false
        notifyPc(device)
        revokeDevice(deviceId)
        return true
    }

    private fun ByteArray.idHex(): String = idHexString()

    companion object {
        /** Issue #19 (Q18): the Phone-side Display Name length cap. */
        const val MAX_DISPLAY_NAME_LENGTH = 64
    }
}
