package id.kemon.ui.devices

import androidx.lifecycle.Lifecycle

/**
 * The Devices return-refresh trigger (issue #19 manual-testing defect 1,
 * correction): pairing marks are re-read from the store when this screen
 * becomes VISIBLE again — the Activity's ON_RESUME after returning from
 * A9. The trigger depends only on the lifecycle, never on state the
 * refresh itself mutates (the previous `state.entries.size` effect key was
 * circular: the count only changed after the refresh ran, so it never
 * fired on return and the removed PC stayed under Paired). Idempotent:
 * [DeviceListState.applyPaired] converges, and the battery-banner check
 * rides along (FR-04).
 */
object DevicesReturnRefresh {
    /** True for the one event that means "Devices is visible again". */
    fun shouldRefreshOn(event: Lifecycle.Event): Boolean =
        event == Lifecycle.Event.ON_RESUME
}
