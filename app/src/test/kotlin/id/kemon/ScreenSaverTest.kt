package id.kemon

import id.kemon.onboarding.OnboardingStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * UX-SPEC section 1 (Q1): rotation and process death restore the screen the
 * user was on; they never reset to Devices. The saver round-trips every
 * screen variant through the saved-state encoding [ScreenSaver].
 */
class ScreenSaverTest {

    @Test
    fun `every screen survives the saved-state round-trip`() {
        val screens: List<Screen> = listOf(
            Screen.Devices,
            Screen.Manual,
            Screen.Pairing(host = "192.168.1.20", port = 47840),
            Screen.Touchpad,
            Screen.Settings(returnToKeyboard = true),
            Screen.Settings(returnToKeyboard = false),
            Screen.PcDetails(deviceIdHex = "ab12cd"),
            // Issue #26 (UX-SPEC A1, Q25): mid-onboarding rotation/process
            // death restores the same step, never resets to Devices.
            Screen.Onboarding(step = OnboardingStep.Install),
            Screen.Onboarding(step = OnboardingStep.Connect),
            Screen.Onboarding(step = OnboardingStep.Use),
        )
        screens.forEach { screen ->
            assertEquals(screen, ScreenSaver.decode(ScreenSaver.encode(screen)))
        }
    }

    @Test
    fun `the saved-state encoding is a plain list of primitives`() {
        // `rememberSaveable` can only persist Bundle-safe values held in a
        // List<*>; the saver must never emit arbitrary objects.
        val encoded = ScreenSaver.encode(Screen.Pairing(host = "192.168.1.20", port = 47840))
        assertTrue(encoded.all { it == null || it is String || it is Int || it is Boolean })
    }

    @Test
    fun `an onboarding encoding without a step name falls back to the first step`() {
        assertEquals(
            Screen.Onboarding(step = OnboardingStep.Install),
            ScreenSaver.decode(listOf("onboarding")),
        )
        assertEquals(
            Screen.Onboarding(step = OnboardingStep.Install),
            ScreenSaver.decode(listOf("onboarding", "mystery")),
        )
    }

    @Test
    fun `an unknown encoding falls back to Devices`() {
        assertEquals(Screen.Devices, ScreenSaver.decode(listOf("mystery")))
        assertEquals(Screen.Devices, ScreenSaver.decode(listOf<Any?>()))
    }
}
