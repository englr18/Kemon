package id.kemon.connection

import id.kemon.pairing.PairedDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualDestinationTest {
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
        val destination = ManualDestinationRouter.route(
            ManualPc("192.168.1.20", 47840),
            listOf(paired),
        )

        assertEquals(ManualDestination.Touchpad, destination)
    }

    @Test
    fun `an unpaired manual address routes to pairing`() {
        val destination = ManualDestinationRouter.route(
            ManualPc("192.168.1.99", 47840),
            listOf(device()),
        )

        assertEquals(ManualDestination.Pairing, destination)
    }

    @Test
    fun `the same host on a different port is not the paired pc`() {
        val destination = ManualDestinationRouter.route(
            ManualPc("192.168.1.20", 47841),
            listOf(device()),
        )

        assertTrue(destination == ManualDestination.Pairing)
    }
}
