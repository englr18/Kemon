package id.kemon.pairing

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingPhaseTest {
    @Test
    fun `a terminal phase lets a new pairing flow start`() {
        // FR-02: a mistyped manual address fails the flow, and the user must be
        // able to correct it and start again without leaving the app.
        listOf(
            PairingPhase.Idle,
            PairingPhase.Error,
            PairingPhase.Success,
        ).forEach { phase ->
            assertFalse("$phase must be retryable", phase.isFlowInFlight)
        }
    }

    @Test
    fun `an in-flight phase owns the state and blocks a second start`() {
        listOf(
            PairingPhase.Connecting,
            PairingPhase.WaitingForValue,
            PairingPhase.Verifying,
            PairingPhase.WaitingForPc,
        ).forEach { phase ->
            assertTrue("$phase must be guarded", phase.isFlowInFlight)
        }
    }
}
