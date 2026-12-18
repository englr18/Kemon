package id.kemon.pairing

/** One Pairing Attempt: two minutes, at most five wrong codes, no global lockout. */
class PairingAttempt private constructor(
    val nonce: ByteArray,
    private val expiresAtMs: Long,
) {
    private var wrongCodes: Int = 0
    private var pcConfirmed: Boolean = false
    private var open: Boolean = true

    val isOpen: Boolean get() = open
    val isPcConfirmed: Boolean get() = pcConfirmed
    val attemptsRemaining: Int get() = MAX_WRONG_CODES - wrongCodes

    fun value(pcFp: ByteArray, phoneFp: ByteArray): String =
        VerificationValue.derive(pcFp, phoneFp, nonce)

    fun isExpired(nowMs: Long): Boolean = open && nowMs >= expiresAtMs

    /** The single explicit PC confirmation; a second call does nothing. */
    fun pcConfirm(nowMs: Long): Boolean {
        if (!open || nowMs >= expiresAtMs || pcConfirmed) {
            if (open && nowMs >= expiresAtMs) open = false
            return false
        }
        pcConfirmed = true
        return true
    }

    fun submit(nowMs: Long, expected: String, provided: String): SubmitOutcome {
        if (!open || nowMs >= expiresAtMs) {
            open = false
            return SubmitOutcome.Expired
        }
        if (expected == provided) return SubmitOutcome.Accepted
        wrongCodes++
        if (wrongCodes >= MAX_WRONG_CODES) {
            open = false
            return SubmitOutcome.Exhausted
        }
        return SubmitOutcome.Wrong(attemptsRemaining)
    }

    fun close() { open = false }

    companion object {
        const val TTL_MS: Long = 120_000L
        const val MAX_WRONG_CODES: Int = 5

        /** Opening is an explicit PC action; the nonce makes each attempt fresh. */
        fun open(nowMs: Long, nonce: ByteArray): PairingAttempt {
            require(nonce.size == 16)
            return PairingAttempt(nonce.copyOf(), nowMs + TTL_MS)
        }
    }
}

sealed class SubmitOutcome {
    data object Accepted : SubmitOutcome()
    data class Wrong(val attemptsRemaining: Int) : SubmitOutcome()
    data object Expired : SubmitOutcome()
    data object Exhausted : SubmitOutcome()
}
