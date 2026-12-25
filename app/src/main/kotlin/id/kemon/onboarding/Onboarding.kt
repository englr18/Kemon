package id.kemon.onboarding

import android.content.Context
import android.content.SharedPreferences

/** The three A1 steps (UX-SPEC A1, SPEC section 11): install, connect, use. */
enum class OnboardingStep {
    Install,
    Connect,
    Use,
    ;

    val isLast: Boolean get() = next() == null

    fun next(): OnboardingStep? = entries.getOrNull(ordinal + 1)

    fun previous(): OnboardingStep? = entries.getOrNull(ordinal - 1)

    companion object {
        fun fromName(name: String?): OnboardingStep =
            entries.firstOrNull { it.name == name } ?: Install
    }
}

/**
 * The pure first-launch gating decision (issue #26, UX-SPEC A1, Q25,
 * review fix 3): onboarding is shown before Devices only when it was never
 * completed or skipped AND no Paired Device exists, so existing paired
 * users never see it after an update.
 */
object OnboardingPlanner {
    fun shouldShow(onboardingCompleted: Boolean, hasPairedDevice: Boolean): Boolean =
        !onboardingCompleted && !hasPairedDevice
}

/**
 * The single agent-download destination (issue #26, UX-SPEC A1, Q26,
 * review fix 15 / narrowed OQ1): both the link and the QR payload read this
 * one named constant; no literal URL is hard-coded in composables. The
 * release ticket sets the final value.
 */
object AgentDownload {
    // TODO(release): set the final GitHub Releases URL when the agent release
    // is published. Do not invent a releases URL here before then.
    const val RELEASES_URL: String = "TODO(release): set the final GitHub Releases URL"
}

/**
 * The persisted "onboarding done/skipped" flag (issue #26): once completed
 * or skipped it never reshows. Kept apart from the Session flags file so the
 * first-run state survives independently of session suppression.
 */
object OnboardingStore {
    private const val PREFS_NAME = "kemon_onboarding"
    private const val KEY_COMPLETED = "onboarding_completed"

    fun isCompleted(context: Context): Boolean = prefs(context).getBoolean(KEY_COMPLETED, false)

    fun markCompleted(context: Context) {
        prefs(context).edit().putBoolean(KEY_COMPLETED, true).apply()
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
