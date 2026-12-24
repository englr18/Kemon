package id.kemon.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #23: pure state-transition decisions behind [PairingViewModel] and
 * [PairingScreen], kept Android-free so the recovery paths are unit-tested
 * (AC3: PC rejection keeps the entry phase alive with attempts-left).
 */
class PairingViewModelLogicTest {

    @Test
    fun `begin started exposes the deadline and the verification value`() {
        val state = PairingViewModelLogic.onBeginStarted(
            begunState = PairingUiState(
                phase = PairingPhase.WaitingForValue,
                deadlineMs = 121_000L,
                verificationValue = "868366",
            ),
        )

        assertEquals(PairingPhase.WaitingForValue, state.phase)
        assertEquals(121_000L, state.deadlineMs)
        assertEquals("868366", state.verificationValue)
    }

    @Test
    fun `pc rejection stays in the entry phase with attempts left and the controller alive`() {
        val before = PairingUiState(
            phase = PairingPhase.WaitingForValue,
            deadlineMs = 121_000L,
            verificationValue = "868366",
        )
        val failure = SubmitResult.Failure("wrong-value", 4)

        val state = PairingViewModelLogic.onSubmitFailure(before, failure)

        assertEquals(PairingPhase.WaitingForValue, state.phase)
        assertEquals(4, state.attemptsRemaining)
        assertEquals(121_000L, state.deadlineMs)
        assertEquals("868366", state.verificationValue)
        assertTrue(PairingViewModelLogic.shouldKeepController(state.phase, failure))
    }

    @Test
    fun `local mismatch stays in the entry phase without attempts left`() {
        val before = PairingUiState(phase = PairingPhase.WaitingForValue)
        val failure = SubmitResult.Failure("verification-value-mismatch")

        val state = PairingViewModelLogic.onSubmitFailure(before, failure)

        assertEquals(PairingPhase.WaitingForValue, state.phase)
        assertNull(state.attemptsRemaining)
        assertTrue(PairingViewModelLogic.shouldKeepController(state.phase, failure))
    }

    @Test
    fun `exhausted expired and connection failures still go to the error phase`() {
        val before = PairingUiState(phase = PairingPhase.WaitingForValue)
        listOf("too-many-attempts", "attempt-expired", "connection-failed").forEach { reason ->
            val failure = SubmitResult.Failure(reason)
            val state = PairingViewModelLogic.onSubmitFailure(before, failure)
            assertEquals(PairingPhase.Error, state.phase)
            assertFalse(PairingViewModelLogic.shouldKeepController(state.phase, failure))
        }
    }

    @Test
    fun `expiry in the entry phase shows expired and expiry waiting returns to devices with reason`() {
        val entry = PairingUiState(phase = PairingPhase.WaitingForValue, deadlineMs = 1_000L)
        val waiting = PairingUiState(phase = PairingPhase.WaitingForPc, deadlineMs = 1_000L)

        assertEquals(PairingPhase.Expired, PairingViewModelLogic.onExpiry(entry).phase)
        assertEquals(PairingPhase.Error, PairingViewModelLogic.onExpiry(waiting).phase)

        // The waiting expiry reaches Devices with the reason via the mapping.
        assertEquals("attempt-expired", PairingViewModelLogic.errorReasonFor(PairingPhase.Error))
    }

    @Test
    fun `countdown formats mm ss and clamps at zero`() {
        assertEquals("02:00", PairingCountdown.format(120_000L))
        assertEquals("01:59", PairingCountdown.format(119_000L))
        assertEquals("00:01", PairingCountdown.format(1_000L))
        assertEquals("00:00", PairingCountdown.format(0L))
        assertEquals("00:00", PairingCountdown.format(-5_000L))
    }

    @Test
    fun `invalid qr is an inline error and camera denial falls back to code entry`() {
        // Q14: unknown QR → inline error, scanning continues (stays in QR phase).
        assertEquals(PairingQrOutcome.InvalidQr, PairingQrOutcome.forRaw("https://example.com"))
        assertEquals(PairingQrOutcome.InvalidQr, PairingQrOutcome.forRaw("kemon://pair?v=x"))

        // Camera denied → automatic fallback to code entry (the screen flips
        // useQr off; the explanation line renders from this decision).
        assertTrue(PairingViewModelLogic.shouldFallbackToCodeEntry(cameraDenied = true))
        assertFalse(PairingViewModelLogic.shouldFallbackToCodeEntry(cameraDenied = false))
    }

    @Test
    fun `cancel keeps the deadline out of the state and ends the flow`() {
        val waiting = PairingUiState(phase = PairingPhase.WaitingForPc, deadlineMs = 1_000L)
        assertNull(PairingViewModelLogic.onCancelled(waiting).deadlineMs)
        assertFalse(PairingViewModelLogic.onCancelled(waiting).phase.isFlowInFlight)
    }
}
