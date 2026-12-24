package id.kemon.pairing

import android.util.Log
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

sealed class BeginResult {
    data class Started(
        val nonce: ByteArray,
        val pcFp: ByteArray,
        /** The SAS the Phone checks entries against; shown in the waiting phase (Q13). */
        val expectedValue: String,
        /** Issue #23 (review fix 7): the hello-anchored expiry, for the Phone countdown. */
        val deadlineMs: Long,
    ) : BeginResult()
    data class Failure(val reason: String) : BeginResult()
}

sealed class SubmitResult {
    data object Accepted : SubmitResult()
    data class Failure(val reason: String, val attemptsRemaining: Int? = null) : SubmitResult()
}

private class LiveSession(
    val nonce: ByteArray,
    val pcFp: ByteArray,
    val expected: String,
    val deadlineMs: Long,
)

/**
 * Drives one pairing over one [ControlChannel] in stages:
 *
 * 1. [begin] connects and sends `hello` as soon as the user opens pairing on
 *    the Phone. The PC can then show its dialog with the Display Name, the
 *    Verification Value and the QR before the user enters anything.
 * 2. [submit] verifies the entered/scanned value locally against the value
 *    derived from both fingerprints, then sends `submit` on the same channel.
 * 3. [waitForConfirmation] repeats `confirm` until the PC's single explicit
 *    tray confirmation arrives or the attempt expires — so clicking Confirm
 *    after the Phone submitted is not a race.
 *
 * A mismatch or any failure creates no Paired Device, and pairing traffic is
 * never passed to the injector callback.
 */
class PairingController(
    private val channel: ControlChannel,
    private val identity: DeviceIdentity,
    private val store: PairedDeviceStore,
    private val injector: (String) -> Unit = {},
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
    /**
     * The PC's name as known before pairing (the discovered advertised name;
     * null for a manual address). Becomes the Phone-side default Display
     * Name — the entry represents the PC on this Phone (issue #19 addendum).
     * Falls back to the pairing host when unknown.
     */
    private val pcName: String? = null,
) {
    private var session: LiveSession? = null

    /** The address this pairing ran over, cached into the Paired Device (FR-04). */
    private var host: String? = null
    private var port: Int? = null

    fun begin(host: String, port: Int): BeginResult {
        try {
            channel.connect(host, port)
            this.host = host
            this.port = port
            channel.send(
                ControlMessage.Hello(
                    ControlMessage.PROTOCOL_VERSION,
                    identity.displayName,
                    Base64.getEncoder().encodeToString(identity.certificateDer),
                ),
            )
            val offer = channel.receive()
            if (offer !is ControlMessage.Offer) {
                return beginFailure("no-open-attempt")
            }
            val nonce = runCatching { Base64.getDecoder().decode(offer.nonce) }.getOrNull()
                ?: return beginFailure("bad-nonce")
            if (nonce.size != 16) return beginFailure("bad-nonce")

            val pcFp = VerificationValue.fingerprint(channel.peerCertificateDer())
            val expected = VerificationValue.derive(pcFp, identity.fingerprint, nonce)
            val deadlineMs = clock() + PairingAttempt.TTL_MS
            session = LiveSession(
                nonce = nonce,
                pcFp = pcFp,
                expected = expected,
                deadlineMs = deadlineMs,
            )
            return BeginResult.Started(nonce, pcFp, expected, deadlineMs)
        } catch (error: Exception) {
            // Raw transport text (e.g. a BoringSSL alert dump) stays in
            // logs only; the VM gets a typed cause, never exception text.
            Log.w(TAG, "pairing begin failed", error)
            return beginFailure(PairingFailureCause.fromThrowable(error).wireReason)
        }
    }

    fun submit(
        value: String,
        scannedNonce: ByteArray? = null,
        scannedPcFp: ByteArray? = null,
    ): SubmitResult {
        val active = session ?: return SubmitResult.Failure("no-session")
        if (scannedNonce != null && !scannedNonce.contentEquals(active.nonce)) {
            return SubmitResult.Failure("qr-nonce-mismatch")
        }
        if (scannedPcFp != null && !scannedPcFp.contentEquals(active.pcFp)) {
            return SubmitResult.Failure("qr-certificate-mismatch")
        }
        // The Phone never trusts the displayed value alone.
        if (clock() >= active.deadlineMs) {
            finish()
            return SubmitResult.Failure("attempt-expired")
        }
        if (!value.contentEquals(active.expected)) {
            return SubmitResult.Failure("verification-value-mismatch")
        }
        return try {
            channel.send(ControlMessage.Submit(ControlMessage.PROTOCOL_VERSION, value))
            when (val reply = channel.receive()) {
                is ControlMessage.SubmitResult -> if (reply.accepted) {
                    SubmitResult.Accepted
                } else {
                    // Issue #23 (Q11): a PC rejection consumes one try but
                    // the attempt (and this controller) stays alive so the
                    // remaining tries are usable.
                    SubmitResult.Failure("wrong-value", reply.attemptsRemaining)
                }
                is ControlMessage.Error -> {
                    if (reply.reason == "attempt-expired" || reply.reason == "too-many-attempts") {
                        finish()
                    }
                    SubmitResult.Failure(reply.reason)
                }
                else -> SubmitResult.Failure("unexpected-reply")
            }
        } catch (error: Exception) {
            Log.w(TAG, "pairing submit failed", error)
            finish()
            SubmitResult.Failure(PairingFailureCause.fromThrowable(error).wireReason)
        }
    }

    /** Retry `confirm` until the PC confirms or the attempt expires. */
    fun waitForConfirmation(): PairingResult {
        val active = session ?: return PairingResult.Failure("no-session")
        return try {
            while (clock() < active.deadlineMs) {
                channel.send(ControlMessage.Confirm(ControlMessage.PROTOCOL_VERSION))
                when (val reply = channel.receive()) {
                    is ControlMessage.Success -> {
                        // Phone-side entry represents the PC: key by the PC
                        // fingerprint, name it after the PC (issue #19
                        // addendum). The Phone's own fingerprint still feeds
                        // the movement key derivation below, unchanged.
                        val device = PairedDevice(
                            deviceId = active.pcFp,
                            displayName = pcName?.takeIf { it.isNotBlank() } ?: host.orEmpty(),
                            pcFp = active.pcFp,
                            movementKey = VerificationValue.movementKey(
                                active.pcFp, identity.fingerprint, active.nonce, identity.fingerprint,
                            ),
                            createdAtMs = clock(),
                            host = host,
                            port = port,
                            lastUsedAtMs = clock(),
                        )
                        store.save(device)
                        finish()
                        return PairingResult.Success(device)
                    }
                    is ControlMessage.Error if reply.reason == "awaiting-pc-confirm" -> {
                        pause(CONFIRM_RETRY_MS)
                    }
                    is ControlMessage.Error -> {
                        val reason = reply.reason
                        finish()
                        return PairingResult.Failure(reason)
                    }
                    else -> {
                        finish()
                        return PairingResult.Failure("unexpected-reply")
                    }
                }
            }
            finish()
            PairingResult.Failure("attempt-expired")
        } catch (error: Exception) {
            Log.w(TAG, "pairing confirm wait failed", error)
            finish()
            PairingResult.Failure(PairingFailureCause.fromThrowable(error).wireReason)
        }
    }

    /**
     * Abandon an in-progress pairing (the user leaves the screen).
     * Issue #23 (Q13, AC4): sends `cancel` first so the PC aborts the
     * Pairing Attempt for good — the code is unusable afterwards — then
     * closes the channel. Best-effort: a dead channel still closes.
     */
    fun cancel() {
        if (session != null) {
            runCatching {
                channel.send(ControlMessage.Cancel(ControlMessage.PROTOCOL_VERSION))
            }
        }
        finish()
    }

    private fun beginFailure(reason: String): BeginResult.Failure {
        closeQuietly()
        return BeginResult.Failure(reason)
    }

    private fun finish() {
        closeQuietly()
    }

    /**
     * Closes the channel without ever throwing to the caller. Teardown is
     * best-effort on every path (expiry, cancel, failure): a close failure
     * — e.g. `NetworkOnMainThreadException` if a caller is ever on the
     * main thread again — must not crash the flow. [TlsControlChannel]
     * closes quietly itself; this guards any other [ControlChannel].
     */
    private fun closeQuietly() {
        runCatching { channel.close() }
        session = null
    }

    companion object {
        private const val CONFIRM_RETRY_MS = 500L
        private const val TAG = "KemonPairing"
    }
}
