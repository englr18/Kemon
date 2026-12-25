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

    /**
     * Issue #24: why the Phone is Disconnected, when the suppression carries
     * a reason (preemption). Persisted so a relaunched preempted Phone still
     * shows "another device connected" on Devices. Clearing suppression
     * clears the reason; a revoked pairing is transient UI, never persisted.
     */
    var disconnectedReason: DisconnectedReason?
}

/** Why the Phone entered Disconnected (issue #24, UX-SPEC section 2). */
enum class DisconnectedReason { Preempted, Revoked }

/** SharedPreferences-backed suppression; survives process death and relaunch. */
class SharedPreferencesSessionSuppression(context: Context) : SessionSuppression {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(SESSION_PREFS_NAME, Context.MODE_PRIVATE)

    override var isExplicitlyDisconnected: Boolean
        get() = prefs.getBoolean(KEY_EXPLICIT_DISCONNECT, false)
        set(value) {
            val edit = prefs.edit().putBoolean(KEY_EXPLICIT_DISCONNECT, value)
            if (!value) edit.remove(KEY_DISCONNECTED_REASON)
            edit.apply()
        }

    override var disconnectedReason: DisconnectedReason?
        get() = prefs.getString(KEY_DISCONNECTED_REASON, null)
            ?.let { name -> DisconnectedReason.entries.firstOrNull { it.name == name } }
        set(value) {
            val edit = prefs.edit()
            if (value != null) edit.putString(KEY_DISCONNECTED_REASON, value.name)
            else edit.remove(KEY_DISCONNECTED_REASON)
            edit.apply()
        }

    companion object {
        private const val KEY_EXPLICIT_DISCONNECT = "explicitly_disconnected"
        private const val KEY_DISCONNECTED_REASON = "disconnected_reason"
    }
}

/** The one SharedPreferences file owning Session flags (suppression + prompt). */
const val SESSION_PREFS_NAME = "kemon_session"
