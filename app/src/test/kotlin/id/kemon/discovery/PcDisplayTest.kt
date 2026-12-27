package id.kemon.discovery

import id.kemon.pairing.PairedDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Main screens show the PC's name, not its address; the address survives
 * only where no name is known yet and on the per-PC detail screen.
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
    fun `a name merely containing a dotted quad is still a name`() {
        assertEquals(
            "Rig 192.168.1.20",
            PcDisplay.pairedTitle(pairedDevice("Rig 192.168.1.20")),
        )
    }

    @Test
    fun `a paired row falls back to the advertised name when the stored name is an address`() {
        // Manually paired (no reported name at pairing time): the stored
        // Display Name is the address, but the live advertisement carries
        // the PC's reported name — the row titles with the reported name.
        val advertised = DeviceListState().upsert(pc("Advertised PC"))
        val state = advertised.applyPaired(listOf(pairedDevice("192.168.1.20")))

        assertEquals("Advertised PC", state.paired().single().pc.name)
    }

    @Test
    fun `a later advertisement supersedes a stored address-as-name on the paired row`() {
        val stored = DeviceListState().applyPaired(listOf(pairedDevice("192.168.1.20")))
        val state = stored.upsert(pc("Advertised PC"))

        assertEquals("Advertised PC", state.paired().single().pc.name)
    }

    @Test
    fun `a row with no known name still shows the address`() {
        // Manual entry before pairing completes: the typed address is the
        // name (upsertManual), so the address subtitle remains.
        val entry = DeviceListState().upsertManual("192.168.1.20", 47840).devices().single()

        assertEquals(DeviceRowSubtitle.Address, PcDisplay.rowSubtitle(entry))
    }
}
