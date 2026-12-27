package id.kemon.ui.devices

import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Locale-aware date/time for the A9 detail screen's last-connected line. */
internal fun formatLastConnected(lastConnectedMs: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        .format(Date(lastConnectedMs))

/**
 * Short date-only form for the Paired row subtitle, so the whole
 * "Last connected …" line fits on one line: month/day for the current
 * year (e.g. "Dec 28"), with the year added for earlier dates.
 */
internal fun formatLastConnectedShort(lastConnectedMs: Long): String {
    val date = Date(lastConnectedMs)
    val isCurrentYear = Calendar.getInstance().apply {
        timeInMillis = System.currentTimeMillis()
    }.get(Calendar.YEAR) == Calendar.getInstance().apply {
        time = date
    }.get(Calendar.YEAR)
    val pattern = if (isCurrentYear) "MMM d" else "MMM d, yyyy"
    return SimpleDateFormat(pattern, Locale.getDefault()).format(date)
}
