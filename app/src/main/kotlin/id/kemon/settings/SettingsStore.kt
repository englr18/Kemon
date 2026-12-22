package id.kemon.settings

import android.content.Context
import android.content.SharedPreferences

/**
 * The exact 1.0 settings subset (SPEC section 11): scroll-direction
 * inversion and paired-device management (FR-11, added in its own issue).
 * Sensitivity, pointer acceleration, theme and vibration are 1.1.
 */
interface SettingsStore {
    /** FR-05: flip the two-finger scroll direction. */
    var invertScroll: Boolean
}

/** JSON-in-SharedPreferences store; survives restarts. */
class SharedPreferencesSettingsStore(context: Context) : SettingsStore {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("kemon_settings", Context.MODE_PRIVATE)

    override var invertScroll: Boolean
        get() = prefs.getBoolean(KEY_INVERT_SCROLL, false)
        set(value) {
            prefs.edit().putBoolean(KEY_INVERT_SCROLL, value).apply()
        }

    companion object {
        private const val KEY_INVERT_SCROLL = "invert_scroll"
    }
}