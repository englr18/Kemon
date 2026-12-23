package id.kemon.session

import android.content.Context
import android.content.SharedPreferences

/**
 * Records that the POST_NOTIFICATIONS permission has been requested once
 * (UX-SPEC review fix 11): it is asked at the first Session start only,
 * never on plain app launch, and never re-asked afterwards. Denial leaves
 * the Session fully usable — the in-app Disconnect remains the stop path.
 */
object NotificationPermissionPrompt {
    private const val PREFS = "kemon_session"
    private const val KEY_PROMPTED = "notification_permission_prompted"

    fun hasBeenPrompted(context: Context): Boolean = prefs(context).getBoolean(KEY_PROMPTED, false)

    fun markPrompted(context: Context) {
        prefs(context).edit().putBoolean(KEY_PROMPTED, true).apply()
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
