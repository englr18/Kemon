package id.kemon.onboarding

import android.content.Context
import android.content.SharedPreferences

/**
 * The persisted "onboarding done/skipped" flag (issue #26): once completed
 * or skipped it never reshows. The write is synchronous ([commit]) so an
 * immediate process kill after Skip/completion cannot lose the flag and
 * reshow A1. Kept apart from the Session flags file so the first-run state
 * survives independently of session suppression.
 */
object OnboardingStore {
    private const val PREFS_NAME = "kemon_onboarding"
    private const val KEY_COMPLETED = "onboarding_completed"

    fun isCompleted(context: Context): Boolean = prefs(context).getBoolean(KEY_COMPLETED, false)

    fun markCompleted(context: Context) {
        prefs(context).edit().putBoolean(KEY_COMPLETED, true).commit()
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
