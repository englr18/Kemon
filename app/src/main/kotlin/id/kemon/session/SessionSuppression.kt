package id.kemon.session

import android.content.Context
import android.content.SharedPreferences

/**
 * The persisted explicit-Disconnect suppression flag (UX-SPEC section 2,
 * Q1/Q4/Q23, review fix 1).
 *
 * An explicit Disconnect (header overflow) or the notification Stop sets it;
 * while set, no auto-reconnect loop runs and launch never auto-opens the
 * Touchpad. An explicit Connect (header overflow while Disconnected, a
 * Paired-row tap in Devices) clears it and starts the Session again.
 * Preemption by another device sets the same flag — this ticket exposes the
 * setter for that path; the preemption ticket drives it.
 */
interface SessionSuppression {
    /** True after an explicit Disconnect/Stop (or preemption) until an explicit Connect. */
    var isExplicitlyDisconnected: Boolean
}

/** SharedPreferences-backed suppression; survives process death and relaunch. */
class SharedPreferencesSessionSuppression(context: Context) : SessionSuppression {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(SESSION_PREFS_NAME, Context.MODE_PRIVATE)

    override var isExplicitlyDisconnected: Boolean
        get() = prefs.getBoolean(KEY_EXPLICIT_DISCONNECT, false)
        set(value) {
            prefs.edit().putBoolean(KEY_EXPLICIT_DISCONNECT, value).apply()
        }

    companion object {
        private const val KEY_EXPLICIT_DISCONNECT = "explicitly_disconnected"
    }
}

/** The one SharedPreferences file owning Session flags (suppression + prompt). */
const val SESSION_PREFS_NAME = "kemon_session"
