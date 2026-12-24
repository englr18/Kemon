package id.kemon.session

import id.kemon.pairing.PairedDevice
import id.kemon.pairing.idHexString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionDevicePickerTest {
    private fun device(id: Byte, lastUsedAtMs: Long? = null, createdAtMs: Long = 1_000L) =
        PairedDevice(
            deviceId = ByteArray(32) { id },
            displayName = "PC $id",
            pcFp = ByteArray(32) { 7 },
            movementKey = ByteArray(32) { 8 },
            createdAtMs = createdAtMs,
            host = "192.168.1.20",
            port = 47840,
            lastUsedAtMs = lastUsedAtMs,
        )

    @Test
    fun `an explicit target wins over the last used device`() {
        // Issue #19 review fix: a Paired-row tap connects to THAT PC, not to
        // whichever Paired Device was used most recently.
        val lastUsed = device(1, lastUsedAtMs = 9_000L)
        val tapped = device(2, lastUsedAtMs = 1_000L)

        val picked = SessionDevicePicker.pick(
            listOf(lastUsed, tapped),
            explicitIdHex = tapped.deviceId.idHexString(),
        )

        assertEquals(tapped, picked)
    }

    @Test
    fun `without an explicit target the last used device wins`() {
        val older = device(1, lastUsedAtMs = 1_000L)
        val newer = device(2, lastUsedAtMs = 9_000L)

        assertEquals(newer, SessionDevicePicker.pick(listOf(older, newer), null))
    }

    @Test
    fun `an explicit target that is gone falls back to the last used device`() {
        val only = device(1, lastUsedAtMs = 5_000L)

        assertEquals(
            only,
            SessionDevicePicker.pick(listOf(only), explicitIdHex = device(9).deviceId.idHexString()),
        )
    }

    @Test
    fun `no paired devices picks nothing`() {
        assertNull(SessionDevicePicker.pick(emptyList(), null))
    }
}
