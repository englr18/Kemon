package id.kemon.pairing

import java.util.Base64

/** Transport seam: the TLS socket implementation lives behind this interface. */
interface ControlChannel {
    fun connect(host: String, port: Int)
    /** DER of the certificate the PC presented in the TLS handshake. */
    fun peerCertificateDer(): ByteArray
    fun send(message: ControlMessage)
    fun receive(): ControlMessage?
    fun close()
}

sealed class PairingResult {
    data class Success(val device: PairedDevice) : PairingResult()
    data class Failure(val reason: String, val attemptsRemaining: Int? = null) : PairingResult()
}

/**
 * Drives one pairing over a [ControlChannel]. The Phone verifies the entered or
 * scanned value against the value it derives from both fingerprints **before**
 * submitting it; a mismatch fails immediately and creates no Paired Device.
 * Pairing traffic is never passed to the injector callback.
 */
class PairingController(
    private val channel: ControlChannel,
    private val identity: DeviceIdentity,
    private val store: PairedDeviceStore,
    private val injector: (String) -> Unit = {},
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    fun pair(
        host: String,
        port: Int,
        value: String,
        scannedNonce: ByteArray? = null,
        scannedPcFp: ByteArray? = null,
    ): PairingResult {
        try {
            channel.connect(host, port)
            channel.send(
                ControlMessage.Hello(
                    ControlMessage.PROTOCOL_VERSION,
                    identity.displayName,
                    Base64.getEncoder().encodeToString(identity.certificateDer),
                ),
            )

            val offer = channel.receive()
            if (offer !is ControlMessage.Offer) {
                return fail("no-open-attempt")
            }
            val nonce = runCatching { Base64.getDecoder().decode(offer.nonce) }.getOrNull()
                ?: return fail("bad-nonce")
            if (nonce.size != 16) return fail("bad-nonce")

            val pcFp = VerificationValue.fingerprint(channel.peerCertificateDer())
            if (scannedNonce != null && !scannedNonce.contentEquals(nonce)) {
                return fail("qr-nonce-mismatch")
            }
            if (scannedPcFp != null && !scannedPcFp.contentEquals(pcFp)) {
                return fail("qr-certificate-mismatch")
            }

            val expected = VerificationValue.derive(pcFp, identity.fingerprint, nonce)
            // Local mutual check: never trust the displayed value alone.
            if (!value.contentEquals(expected)) {
                return fail("verification-value-mismatch")
            }

            channel.send(ControlMessage.Submit(ControlMessage.PROTOCOL_VERSION, value))
            when (val result = channel.receive()) {
                is ControlMessage.SubmitResult -> {
                    if (!result.accepted) {
                        return fail("wrong-value", result.attemptsRemaining)
                    }
                }
                is ControlMessage.Error -> return fail(result.reason)
                else -> return fail("unexpected-reply")
            }

            channel.send(ControlMessage.Confirm(ControlMessage.PROTOCOL_VERSION))
            when (val result = channel.receive()) {
                is ControlMessage.Success -> {
                    val device = PairedDevice(
                        deviceId = identity.fingerprint,
                        displayName = identity.displayName,
                        pcFp = pcFp,
                        movementKey = VerificationValue.movementKey(
                            pcFp, identity.fingerprint, nonce, identity.fingerprint,
                        ),
                        createdAtMs = clock(),
                    )
                    store.save(device)
                    return PairingResult.Success(device)
                }
                is ControlMessage.Error -> return fail(result.reason)
                else -> return fail("unexpected-reply")
            }
        } finally {
            channel.close()
        }
    }

    private fun fail(
        reason: String,
        attemptsRemaining: Int? = null,
    ): PairingResult.Failure {
        // No Paired Device is created on any failure, and no input is injected.
        return PairingResult.Failure(reason, attemptsRemaining)
    }
}
