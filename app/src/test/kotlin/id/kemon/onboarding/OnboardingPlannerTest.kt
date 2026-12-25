package id.kemon.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #26 (UX-SPEC A1, Q25, review fix 3): onboarding shows before Devices
 * only when it was never completed/skipped AND no Paired Device exists, so
 * existing paired users never see it after an update.
 */
class OnboardingPlannerTest {

    @Test
    fun `fresh install without a paired device shows onboarding`() {
        assertTrue(
            OnboardingPlanner.shouldShow(
                onboardingCompleted = false,
                hasPairedDevice = false,
            ),
        )
    }

    @Test
    fun `completed or skipped onboarding never reshows`() {
        assertFalse(
            OnboardingPlanner.shouldShow(
                onboardingCompleted = true,
                hasPairedDevice = false,
            ),
        )
    }

    @Test
    fun `an existing paired device skips onboarding even if never completed`() {
        assertFalse(
            OnboardingPlanner.shouldShow(
                onboardingCompleted = false,
                hasPairedDevice = true,
            ),
        )
        assertFalse(
            OnboardingPlanner.shouldShow(
                onboardingCompleted = true,
                hasPairedDevice = true,
            ),
        )
    }

    @Test
    fun `steps advance install to connect to use and stop there`() {
        assertEquals(OnboardingStep.Install, OnboardingStep.entries.first())
        assertEquals(OnboardingStep.Connect, OnboardingStep.Install.next())
        assertEquals(OnboardingStep.Use, OnboardingStep.Connect.next())
        assertNull(OnboardingStep.Use.next())
        assertFalse(OnboardingStep.Install.isLast)
        assertFalse(OnboardingStep.Connect.isLast)
        assertTrue(OnboardingStep.Use.isLast)
    }

    @Test
    fun `steps step back towards install and stop there`() {
        assertEquals(OnboardingStep.Install, OnboardingStep.Connect.previous())
        assertEquals(OnboardingStep.Connect, OnboardingStep.Use.previous())
        assertNull(OnboardingStep.Install.previous())
    }

    @Test
    fun `only the install step is first`() {
        assertTrue(OnboardingStep.Install.isFirst)
        assertFalse(OnboardingStep.Connect.isFirst)
        assertFalse(OnboardingStep.Use.isFirst)
    }

    @Test
    fun `a restored onboarding screen is gated by the same shouldShow decision`() {
        // Spec review (c): a saved bundle that lands back on A1 (kill between
        // markCompleted and the Devices saved-state write) must re-check
        // completion/paired state instead of unconditionally reshowing.
        assertEquals(
            id.kemon.Screen.Devices,
            OnboardingPlanner.restoreOrFallback(
                restored = id.kemon.Screen.Onboarding(OnboardingStep.Connect),
                onboardingCompleted = true,
                hasPairedDevice = false,
            ),
        )
        assertEquals(
            id.kemon.Screen.Devices,
            OnboardingPlanner.restoreOrFallback(
                restored = id.kemon.Screen.Onboarding(OnboardingStep.Use),
                onboardingCompleted = false,
                hasPairedDevice = true,
            ),
        )
        assertEquals(
            id.kemon.Screen.Onboarding(OnboardingStep.Connect),
            OnboardingPlanner.restoreOrFallback(
                restored = id.kemon.Screen.Onboarding(OnboardingStep.Connect),
                onboardingCompleted = false,
                hasPairedDevice = false,
            ),
        )
        // Non-onboarding restored screens pass through untouched.
        assertEquals(
            id.kemon.Screen.Touchpad,
            OnboardingPlanner.restoreOrFallback(
                restored = id.kemon.Screen.Touchpad,
                onboardingCompleted = true,
                hasPairedDevice = true,
            ),
        )
    }
}
