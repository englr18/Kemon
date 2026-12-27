package id.kemon.ui.devices

import java.text.DateFormat
import java.util.Date

/** Locale-aware date/time shared by the A9 detail screen and the Paired row. */
internal fun formatLastConnected(lastConnectedMs: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        .format(Date(lastConnectedMs))
