package id.kemon.discovery

import id.kemon.pairing.PairedDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Display-name ticket (`.scratch/display-name/issues/01`): main screens show
 * the PC's Display Name, not its address; the address survives only where no
 * name is known yet and on the per-PC detail screen.
 */
class PcDisplayTest {
    private fun pairedDevice(
        name: String,
        host: String? = "192.168.1.20",
        lastUsedAtMs: Long? = 5_000L,
    ) = PairedDevice(
        deviceId = ByteArray(32) { 3 },
        displayName = name,
        pcFp = ByteArray(32) { 7 },
        movementKey = ByteArray(32) { 8 },
        createdAtMs = 1_000L,
        host = host,
        port = 47840,
        lastUsedAtMs = lastUsedAtMs,
    )

    private fun pc(name: String, host: String = "192.168.1.20") = DiscoveredPc(
        instanceId = "id-1",
        name = name,
        host = host,
        port = 47840,
        protocolVersion = 1,
    )

    @Test
    fun `paired title is the display name, not the cached address`() {
        assertEquals("Living Room PC", PcDisplay.pairedTitle(pairedDevice("Living Room PC")))
    }

    @Test
    fun `renaming the paired device changes the title`() {
        val renamed = pairedDevice("Old name").copy(displayName = "New name")

        assertEquals("New name", PcDisplay.pairedTitle(renamed))
    }

    @Test
    fun `a stored address where a name should be is not shown as a name`() {
        // Pairing without a reported PC name stores the host as the name
        // (PairingController); the display choice must not headline it.
        assertNull(PcDisplay.pairedTitle(pairedDevice("192.168.1.20")))
        assertNull(PcDisplay.pairedTitle(pairedDevice("192.168.1.99", host = "192.168.1.20")))
        assertNull(PcDisplay.pairedTitle(null))
    }

    @Test
    fun `a paired row subtitle is last-connected information, never the address`() {
        val entry = DeviceListEntry(
            pc = pc("Living Room PC"),
            pairedDevice = pairedDevice("Living Room PC"),
            lastUsedAtMs = 5_000L,
        )

        assertEquals(DeviceRowSubtitle.LastConnected, PcDisplay.rowSubtitle(entry))
    }

    @Test
    fun `a discovered row with a reported name shows no address subtitle`() {
        val entry = DeviceListEntry(pc = pc("Advertised PC"))

        assertEquals(DeviceRowSubtitle.None, PcDisplay.rowSubtitle(entry))
    }

    @Test
    fun `a row with no known name still shows the address`() {
        // Manual entry before pairing completes: the typed address is the
        // name (upsertManual), so the address subtitle remains (ticket req 5).
        val entry = DeviceListState().upsertManual("192.168.1.20", 47840).devices().single()

        assertEquals(DeviceRowSubtitle.Address, PcDisplay.rowSubtitle(entry))
    }
}
