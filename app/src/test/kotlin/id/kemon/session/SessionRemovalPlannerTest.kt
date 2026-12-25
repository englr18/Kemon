package id.kemon.session

import id.kemon.pairing.PairedDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #24 (Q21, review fix 2): an explicit `not-paired` refusal matched to
 * the expected PC fingerprint removes the Paired entry from the Phone's list
 * and stops auto-reconnect for it; the Pair-again route keeps host/port/name
 * transiently without keeping the Paired entry. A timeout/unreachable/wrong-PC
 * outcome never removes anything.
 */
class SessionRemovalPlannerTest {

    private fun device(
        host: String? = "192.168.1.20",
        port: Int? = 47840,
        displayName: String = "Living Room PC",
    ) = PairedDevice(
        deviceId = ByteArray(32) { 1 },
        displayName = displayName,
        pcFp = ByteArray(32) { 2 },
        movementKey = ByteArray(32) { 3 },
        createdAtMs = 1_000L,
        host = host,
        port = port,
    )

    @Test
    fun `a not-paired refusal removes the entry and keeps the pair-again route`() {
        val device = device()
        val plan = SessionRemovalPlanner.plan(
            outcome = SessionRemovalOutcome.NotPaired,
            device = device,
            remainingDevices = emptyList(),
        )

        assertTrue(plan.removeEntry)
        assertEquals(DisconnectedReason.Revoked, plan.reason)
        assertEquals(device.deviceId.idHexStringForTest, plan.removedDeviceIdHex)
        assertEquals(
            RevokedPairingRoute.Direct(host = "192.168.1.20", port = 47840, pcName = "Living Room PC"),
            plan.pairAgainRoute,
        )
    }

    @Test
    fun `the pair-again route falls back to mdns when no address is cached`() {
        val plan = SessionRemovalPlanner.plan(
            outcome = SessionRemovalOutcome.NotPaired,
            device = device(host = null, port = null),
            remainingDevices = emptyList(),
        )

        assertEquals(
            RevokedPairingRoute.PairAgainViaDiscovery,
            plan.pairAgainRoute,
        )
    }

    @Test
    fun `a refusal stops the loop only when no paired device remains`() {
        val other = device().copy(deviceId = ByteArray(32) { 9 })

        val plan = SessionRemovalPlanner.plan(
            outcome = SessionRemovalOutcome.NotPaired,
            device = device(),
            remainingDevices = listOf(other),
        )

        assertTrue(plan.removeEntry)
        assertFalse("another Paired Device remains connectable", plan.stopLoop)
    }

    @Test
    fun `an unreachable outcome removes nothing and keeps reconnecting`() {
        val plan = SessionRemovalPlanner.plan(
            outcome = SessionRemovalOutcome.Unreachable,
            device = device(),
            remainingDevices = emptyList(),
        )

        assertFalse(plan.removeEntry)
        assertNull(plan.pairAgainRoute)
        assertEquals(SessionEndPlan.Retry, plan.endPlan)
    }

    @Test
    fun `a wrong-pc outcome removes nothing and keeps reconnecting`() {
        val plan = SessionRemovalPlanner.plan(
            outcome = SessionRemovalOutcome.WrongPc,
            device = device(),
            remainingDevices = emptyList(),
        )

        assertFalse(plan.removeEntry)
        assertNull(plan.pairAgainRoute)
        assertEquals(SessionEndPlan.Retry, plan.endPlan)
    }

    @Test
    fun `a rejected outcome other than not-paired removes nothing`() {
        val plan = SessionRemovalPlanner.plan(
            outcome = SessionRemovalOutcome.Rejected("paused"),
            device = device(),
            remainingDevices = emptyList(),
        )

        assertFalse(plan.removeEntry)
        assertNull(plan.pairAgainRoute)
        assertEquals(SessionEndPlan.Retry, plan.endPlan)
    }

    private val ByteArray.idHexStringForTest: String
        get() = joinToString("") { "%02x".format(it) }
}
