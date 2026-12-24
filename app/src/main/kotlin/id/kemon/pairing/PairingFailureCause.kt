package id.kemon.pairing

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Typed pairing-failure causes (issue #23 addendum, manual session): the
 * AC5 "Devices with the reason" surface must never show raw exception
 * text — a BoringSSL `TLSV1_ALERT_ACCESS_DENIED` dump reached Devices
 * verbatim because `error.message` was used as the failure reason.
 *
 * Every raw reason/exception is classified here into one of these causes;
 * the ViewModel renders human copy from the cause and the raw text stays
 * in logs only. [wireReason] is the canonical string the controller
 * hands back, so the VM classifies uniformly.
 */
enum class PairingFailureCause(val wireReason: String) {
    /** Attempt expired (countdown, pre-hello window, or a TLS alert abort). */
    Expired("attempt-expired"),
    /** PC rejected the value (wrong code / tries exhausted). */
    Rejected("wrong-value"),
    /** Local SAS mismatch — never reached the PC counter (Q11). */
    Mismatch("verification-value-mismatch"),
    /** QR nonce/certificate does not belong to this attempt. */
    QrMismatch("qr-nonce-mismatch"),
    /** Agent unreachable (refused, timeout, unknown host, EOF). */
    Unreachable("connection-failed"),
    /** Anything unmapped: generic pairing-failed copy, never raw text. */
    Generic("generic-failure");

    companion object {
        /**
         * Classifies a wire reason string. Unknown strings — including raw
         * exception dumps that predate the typed mapping — fall to
         * [Generic]; they never reach the UI.
         */
        fun classify(reason: String?): PairingFailureCause = when (reason) {
            Expired.wireReason, "no-open-attempt" -> Expired
            Rejected.wireReason, "too-many-attempts" -> Rejected
            Mismatch.wireReason -> Mismatch
            QrMismatch.wireReason, "qr-certificate-mismatch" -> QrMismatch
            Unreachable.wireReason, "no-session", "unexpected-reply",
            "bad-nonce", "bad-phone-certificate", "hello-required",
            "submit-required" -> Unreachable
            else -> if (reason != null && looksLikeTlsAbort(reason)) Expired else Generic
        }

        /** Classifies a thrown transport failure. */
        fun fromThrowable(error: Throwable): PairingFailureCause = when {
            error is SSLException && looksLikeTlsAbort(error.message) -> Expired
            error is SSLException -> Unreachable
            error is ConnectException ||
                error is SocketTimeoutException ||
                error is UnknownHostException ||
                error is IOException -> Unreachable
            else -> classify(error.message)
        }

        /**
         * A TLS alert abort (e.g. the agent rejecting a hello on a stale
         * attempt) reads as "the attempt is gone" to the user: expired.
         * Detection is by the alert token, never by surfacing the text.
         */
        private fun looksLikeTlsAbort(text: String?): Boolean =
            text != null && text.contains("TLSV1_ALERT", ignoreCase = true)
    }
}
