package id.kemon.pairing

/**
 * The pure, Android-free state decisions behind [PairingViewModel] and the
 * Pairing screen (issue #23). Kept separate so the recovery paths — PC
 * rejection staying in the entry phase, expiry splitting entry/waiting,
 * camera-denied fallback, invalid-QR handling — are unit-tested without a
 * device (AC3).
 */
object PairingViewModelLogic {

    /** Reasons that keep the controller alive for the next try (Q11). */
    private val RETRYABLE_REASONS = setOf(
        "verification-value-mismatch",
        "qr-nonce-mismatch",
        "qr-certificate-mismatch",
        "wrong-value",
    )

    /** Expiry failures land in the entry-phase expired state (Q15), not Error. */
    private val EXPIRED_REASONS = setOf("attempt-expired", "no-open-attempt")

    /**
     * A failed submission: a local mismatch or a PC rejection stays in the
     * entry phase (deadline + verification value ride along, attempts-left
     * only from a PC rejection); exhaustion, expiry, and connection loss
     * still land in Error with the controller finished.
     */
    fun onSubmitFailure(before: PairingUiState, failure: SubmitResult.Failure): PairingUiState =
        when {
            failure.reason in RETRYABLE_REASONS -> before.copy(
                phase = PairingPhase.WaitingForValue,
                attemptsRemaining = failure.attemptsRemaining,
                message = null,
            )
            // Issue #23 (Q15): a submit that discovers expiry shows the same
            // expired state as the countdown, wherever the expiry was seen.
            failure.reason in EXPIRED_REASONS -> before.copy(
                phase = PairingPhase.Expired,
                attemptsRemaining = failure.attemptsRemaining,
            )
            else -> PairingUiState(
                phase = PairingPhase.Error,
                message = null,
                attemptsRemaining = failure.attemptsRemaining,
            )
        }

    fun shouldKeepController(phase: PairingPhase, failure: SubmitResult.Failure): Boolean =
        phase == PairingPhase.WaitingForValue && failure.reason in RETRYABLE_REASONS

    /**
     * The countdown reached zero. In the entry phase the Phone shows the
     * expired state with Request new code (Q15 — no silent re-open); while
     * waiting for the PC it returns to Devices with the reason (Q13).
     */
    fun onExpiry(state: PairingUiState): PairingUiState = when (state.phase) {
        PairingPhase.WaitingForValue, PairingPhase.Verifying ->
            state.copy(phase = PairingPhase.Expired)
        PairingPhase.WaitingForPc -> PairingUiState(phase = PairingPhase.Error)
        else -> state
    }

    /** The user cancelled (Cancel button or Back leave): no live deadline remains. */
    fun onCancelled(): PairingUiState = PairingUiState(phase = PairingPhase.Error)
}

/** Issue #23 (review fix 7): the Phone-side expiry countdown text. */
object PairingCountdown {
    fun format(remainingMs: Long): String {
        val clamped = remainingMs.coerceAtLeast(0L)
        val totalSeconds = (clamped + 999L) / 1_000L
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        return "%02d:%02d".format(minutes, seconds)
    }
}

/** Q14: what a scanned raw string means for the QR phase. */
sealed class PairingQrOutcome {
    data class Valid(val payload: QrPayload) : PairingQrOutcome()
    data object InvalidQr : PairingQrOutcome()

    companion object {
        fun forRaw(raw: String): PairingQrOutcome =
            QrPayload.decode(raw)?.let { Valid(it) } ?: InvalidQr
    }
}
