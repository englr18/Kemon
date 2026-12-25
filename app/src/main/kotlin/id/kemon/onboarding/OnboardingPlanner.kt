package id.kemon.onboarding

import id.kemon.Screen

/**
 * The pure first-launch gating decision (issue #26, UX-SPEC A1, Q25,
 * review fix 3): onboarding is shown before Devices only when it was never
 * completed or skipped AND no Paired Device exists, so existing paired
 * users never see it after an update. The same check also guards a restored
 * saved screen: a completed user never lands back on A1 after process death.
 */
object OnboardingPlanner {
    fun shouldShow(onboardingCompleted: Boolean, hasPairedDevice: Boolean): Boolean =
        !onboardingCompleted && !hasPairedDevice

    /**
     * Guards a restored saved-state screen: an [Screen.Onboarding] restored
     * after completion (or with a Paired Device now present) falls back to
     * Devices; every other screen passes through untouched.
     */
    internal fun restoreOrFallback(
        restored: Screen,
        onboardingCompleted: Boolean,
        hasPairedDevice: Boolean,
    ): Screen =
        if (restored is Screen.Onboarding &&
            !shouldShow(onboardingCompleted, hasPairedDevice)
        ) {
            Screen.Devices
        } else {
            restored
        }
}
