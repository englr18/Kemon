package id.kemon

import androidx.compose.runtime.saveable.Saver
import id.kemon.onboarding.OnboardingStep

/** The screen stack; a manual entry and a discovered row end in the same Pairing flow. */
internal sealed interface Screen {
    data object Devices : Screen
    data object Manual : Screen
    data class Pairing(val host: String, val port: Int, val pcName: String? = null) : Screen
    data object Touchpad : Screen
    /**
     * Settings (UX-SPEC section 4.1), reached only from the A7/A8 header
     * overflow. [returnToKeyboard] records the originating mode (issue #22,
     * Q23 as corrected): Back returns to Keyboard when entered from there,
     * Touchpad otherwise — the old boolean only remembered Touchpad, so
     * Keyboard mode was lost across the navigation.
     */
    data class Settings(val returnToKeyboard: Boolean = false) : Screen

    /** A9 PC details (issue #19): keyed by the Paired Device identity hex. */
    data class PcDetails(val deviceIdHex: String) : Screen

    /**
     * A1 onboarding (issue #26, UX-SPEC A1/Q25): first run only, before
     * Devices. [step] is saved with the screen so rotation/process death
     * mid-onboarding restores the same step.
     */
    data class Onboarding(val step: OnboardingStep = OnboardingStep.Install) : Screen
}

/**
 * Saved-state encoding for [Screen] (UX-SPEC section 1, Q1): rotation and
 * process death restore the screen the user was on instead of resetting to
 * Devices. The encoding is a flat list of Bundle-safe primitives so it can
 * ride `rememberSaveable` directly.
 */
internal object ScreenSaver {
    private const val TAG_DEVICES = "devices"
    private const val TAG_MANUAL = "manual"
    private const val TAG_PAIRING = "pairing"
    private const val TAG_TOUCHPAD = "touchpad"
    private const val TAG_SETTINGS = "settings"
    private const val TAG_PC_DETAILS = "pc-details"
    private const val TAG_ONBOARDING = "onboarding"

    /** Encodes [screen] to Bundle-safe saved-state primitives. */
    fun encode(screen: Screen): List<Any?> = when (screen) {
        Screen.Devices -> listOf(TAG_DEVICES)
        Screen.Manual -> listOf(TAG_MANUAL)
        is Screen.Pairing -> listOf(TAG_PAIRING, screen.host, screen.port, screen.pcName)
        Screen.Touchpad -> listOf(TAG_TOUCHPAD)
        is Screen.Settings -> listOf(TAG_SETTINGS, screen.returnToKeyboard)
        is Screen.PcDetails -> listOf(TAG_PC_DETAILS, screen.deviceIdHex)
        is Screen.Onboarding -> listOf(TAG_ONBOARDING, screen.step.name)
    }

    /** Decodes saved state from [encode]; unknown encodings fall back to Devices. */
    fun decode(saved: List<*>?): Screen = when (saved?.firstOrNull()) {
        TAG_MANUAL -> Screen.Manual
        TAG_TOUCHPAD -> Screen.Touchpad
        TAG_PAIRING -> {
            val host = saved.getOrNull(1) as? String
            val port = saved.getOrNull(2) as? Int
            val pcName = saved.getOrNull(3) as? String
            if (host != null && port != null) Screen.Pairing(host, port, pcName) else Screen.Devices
        }
        TAG_SETTINGS -> Screen.Settings(
            returnToKeyboard = saved.getOrNull(1) as? Boolean ?: false,
        )
        TAG_PC_DETAILS -> {
            val deviceIdHex = saved.getOrNull(1) as? String
            if (deviceIdHex != null) Screen.PcDetails(deviceIdHex) else Screen.Devices
        }
        TAG_ONBOARDING -> Screen.Onboarding(
            step = OnboardingStep.fromName(saved.getOrNull(1) as? String),
        )
        else -> Screen.Devices
    }

    /** Compose saver bridging [encode]/[decode] for `rememberSaveable`. */
    val Saver: Saver<Screen, List<Any?>> = Saver(
        save = { encode(it) },
        restore = { decode(it) },
    )
}
