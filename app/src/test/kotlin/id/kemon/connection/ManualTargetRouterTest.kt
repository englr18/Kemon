package id.kemon.connection

import id.kemon.pairing.PairedDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualTargetRouterTest {
    private fun device(host: String? = "192.168.1.20", port: Int? = 47840) = PairedDevice(
        deviceId = ByteArray(32) { 3 },
        displayName = "Living Room PC",
        pcFp = ByteArray(32) { 7 },
        movementKey = ByteArray(32) { 8 },
        createdAtMs = 1_000L,
        host = host,
        port = port,
    )

    @Test
    fun `a manually addressed paired pc routes to the touchpad, never pairing`() {
        // Issue #19 (A3 exit, Q12/Q16): manual connect to an already-paired
        // PC lands on Touchpad.
        val paired = device()
        val target = ManualTargetRouter.route(
            ManualPc("192.168.1.20", 47840),
            listOf(paired),
        )

        assertTrue(target is ManualTarget.Touchpad)
        assertEquals(paired, (target as ManualTarget.Touchpad).device)
    }

    @Test
    fun `an unpaired manual address routes to pairing`() {
        val pc = ManualPc("192.168.1.99", 47840)
        val target = ManualTargetRouter.route(pc, listOf(device()))

        assertEquals(ManualTarget.Pairing(pc), target)
    }

    @Test
    fun `the same host on a different port is not the paired pc`() {
        val target = ManualTargetRouter.route(
            ManualPc("192.168.1.20", 47841),
            listOf(device()),
        )

        assertTrue(target is ManualTarget.Pairing)
    }
}
