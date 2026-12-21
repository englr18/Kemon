package id.kemon.session

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings

/**
 * FR-04: the reconnect path only works when the OS lets the Phone's network
 * stack run, so the app guides the user through the battery-optimization
 * exception (SPEC section 8). Exclusion is requested, never forced.
 */
object BatteryOptimizations {
    fun isExcluded(context: Context): Boolean {
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return power.isIgnoringBatteryOptimizations(context.packageName)
    }

    /** Opens the system dialog asking to exclude this app. */
    fun requestIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}"),
        )
}
