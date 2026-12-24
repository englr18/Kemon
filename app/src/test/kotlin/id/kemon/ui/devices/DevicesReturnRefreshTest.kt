package id.kemon.ui.devices

import androidx.lifecycle.Lifecycle
import id.kemon.discovery.DeviceListState
import id.kemon.pairing.PairedDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #19 manual-testing defect 1 (correction): returning from A9
 * (rename/remove) must refresh the paired marks from the store. The trigger
 * is the lifecycle ON_RESUME event — never state the refresh itself
 * mutates (the previous entry-count key was circular and never fired).
 * The eviction when it does fire is [DeviceListState.applyPaired]'s job.
 */
class DevicesReturnRefreshTest {
    private fun device(name: String, id: Byte = 3) = PairedDevice(
        deviceId = ByteArray(32) { id },
        displayName = name,
        pcFp = ByteArray(32) { id },
        movementKey = ByteArray(32) { 8 },
        createdAtMs = 1_000L,
        host = "192.168.1.20",
        port = 47840,
    )

    private class RefreshHarness {
        var state = DeviceListState().applyPaired(listOf(device("PC")))
        var refreshes = 0
        var batteryChecks = 0

        /** Mirrors DeviceListScreen's ON_RESUME handler. */
        fun onResume() {
            refresh()
        }

        /** The same refresh the screen runs, battery check included. */
        fun refresh(store: List<PairedDevice> = emptyList()) {
            refreshes++
            batteryChecks++
            state = state.applyPaired(store)
        }

        private fun device(name: String, id: Byte = 3) = PairedDevice(
            deviceId = ByteArray(32) { id },
            displayName = name,
            pcFp = ByteArray(32) { id },
            movementKey = ByteArray(32) { 8 },
            createdAtMs = 1_000L,
            host = "192.168.1.20",
            port = 47840,
        )
    }

    @Test
    fun `on resume after an offline removal drops the removed pc from paired`() {
        val harness = RefreshHarness()
        assertEquals(1, harness.state.paired().size)

        // A9 Remove deleted the store entry while Devices was backgrounded;
        // ON_RESUME is the first moment Devices can see that.
        harness.onResume()

        assertTrue(harness.state.paired().isEmpty())
        assertEquals(1, harness.refreshes)
        assertEquals(1, harness.batteryChecks)
    }

    @Test
    fun `on resume refresh is idempotent`() {
        val harness = RefreshHarness()

        harness.onResume()
        val afterFirst = harness.state
        harness.onResume()

        assertEquals(afterFirst, harness.state)
        assertEquals(2, harness.refreshes)
    }

    @Test
    fun `non-resume lifecycle events do not refresh`() {
        // STOP/PAUSE (leaving for A9) must not refresh: only RESUMED does.
        assertFalse(DevicesReturnRefresh.shouldRefreshOn(Lifecycle.Event.ON_PAUSE))
        assertFalse(DevicesReturnRefresh.shouldRefreshOn(Lifecycle.Event.ON_STOP))
        assertTrue(DevicesReturnRefresh.shouldRefreshOn(Lifecycle.Event.ON_RESUME))
    }
}
