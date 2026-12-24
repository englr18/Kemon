package id.kemon.discovery

import id.kemon.pairing.PairedDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceListStateTest {
    private fun pc(id: String, name: String) = DiscoveredPc(
        instanceId = id,
        name = name,
        host = "192.168.1.20",
        port = 47840,
        protocolVersion = 1,
    )

    @Test
    fun `upsert replaces the same instance instead of duplicating it`() {
        val state = DeviceListState()
            .upsert(pc("id-1", "Old name"))
            .upsert(pc("id-1", "New name"))

        assertEquals(1, state.devices().size)
        assertEquals("New name", state.devices().single().pc.name)
    }

    // Issue #19 manual-testing fix: only a Paired row may survive offline.
    // A lost unpaired discovered row leaves the list (Discovered shows PCs
    // that are actually discovered, UX-SPEC A2), so the full
    // causes-plus-Retry empty state can appear (AC5). Re-advertisement
    // re-adds it online.

    @Test
    fun `a lost unpaired discovered row disappears and the empty state condition holds`() {
        val lost = DeviceListState().upsert(pc("id-1", "PC")).markLost("id-1")

        assertTrue(lost.devices().isEmpty())
        assertTrue(lost.discovered().isEmpty())
        assertTrue(lost.paired().isEmpty())
    }

    @Test
    fun `a lost paired row stays and flips offline`() {
        val state = DeviceListState()
            .upsert(pc("id-1", "Advertised PC"))
            .applyPaired(listOf(pairedDevice("Stored PC")))
            .markLost("id-1")

        val paired = state.paired()
        assertEquals(1, paired.size)
        assertFalse(paired.single().isOnline)
        assertTrue(state.discovered().isEmpty())
    }

    @Test
    fun `re-advertisement after loss re-adds the discovered row online`() {
        val lost = DeviceListState().upsert(pc("id-1", "PC")).markLost("id-1")
        val found = lost.upsert(pc("id-1", "PC"))

        assertEquals(1, found.devices().size)
        assertTrue(found.devices().single().isOnline)
        assertEquals(1, found.discovered().size)
    }

    // Issue #19 manual-testing defect 1: after an offline A9 Remove, the
    // Devices refresh must drop the removed PC from Paired immediately —
    // including when the row still carries its live advertisement key.

    @Test
    fun `applying an empty store after offline removal clears every paired row`() {
        val state = DeviceListState()
            .applyPaired(listOf(pairedDevice("Gone PC")))
            .markLost("paired:${pairedDevice("Gone PC").idHex}")
            .applyPaired(emptyList())

        assertTrue(state.paired().isEmpty())
        assertTrue(state.devices().isEmpty())
    }

    @Test
    fun `a removed paired row that was discovered drops out, not back to discovered`() {
        val state = DeviceListState()
            .upsert(pc("id-1", "Advertised PC"))
            .applyPaired(listOf(pairedDevice("Stored PC")))
            .applyPaired(emptyList())

        assertTrue(state.paired().isEmpty())
        assertTrue(state.discovered().isEmpty())
        assertTrue(state.devices().isEmpty())
    }

    @Test
    fun `a lost manual row stays by explicit user action`() {
        // Rule: a typed PC stays — the user added it on purpose and mDNS
        // never watches it, so a lost event for its instance id must not
        // silently drop it. (A live advertisement for the same address
        // still supersedes it; see upsert.)
        val state = DeviceListState()
            .upsertManual("192.168.1.20", 47840)
            .markLost("manual:192.168.1.20:47840")

        assertEquals(1, state.devices().size)
        assertFalse(state.devices().single().isOnline)
        assertEquals(1, state.discovered().size)
    }

    @Test
    fun `losing an unknown instance is a no-op`() {
        val initial = DeviceListState().upsert(pc("id-1", "PC"))
        assertEquals(initial, initial.markLost("unknown"))
    }

    @Test
    fun `devices are ordered last used first then paired then online then name`() {
        val used = DeviceListEntry(pc("a", "A"), lastUsedAtMs = 2_000L)
        val paired = DeviceListEntry(
            pc("b", "B"),
            pairedDevice = pairedDevice("B", id = 7),
        )
        val online = DeviceListEntry(pc("c", "C"))
        val offline = DeviceListEntry(pc("d", "D"), isOnline = false)
        val alpha = DeviceListEntry(pc("e", "A2"))
        val state = DeviceListState(
            entries = mapOf("e" to alpha, "d" to offline, "c" to online, "b" to paired, "a" to used),
        )

        assertEquals(
            listOf("A", "B", "A2", "C", "D"),
            state.devices().map { it.pc.name },
        )
    }

    @Test
    fun `an error message does not discard discovered devices`() {
        val state = DeviceListState().upsert(pc("id-1", "PC")).withError("Discovery failed")

        assertEquals("Discovery failed", state.discoveryError)
        assertEquals(1, state.devices().size)
    }

    @Test
    fun `a manually typed PC appears once and is online`() {
        val state = DeviceListState().upsertManual("192.168.1.20", 47840)

        val entry = state.devices().single()
        assertTrue(entry.isOnline)
        assertEquals("192.168.1.20", entry.pc.host)
        assertEquals(47840, entry.pc.port)
        assertEquals(DiscoveryProtocol.SUPPORTED_VERSION, entry.pc.protocolVersion)
    }

    @Test
    fun `re-adding the same manual PC does not duplicate the row`() {
        val state = DeviceListState()
            .upsertManual("192.168.1.20", 47840)
            .upsertManual("192.168.1.20", 47840)

        assertEquals(1, state.devices().size)
    }

    @Test
    fun `a manual add merges with a discovered PC at the same address`() {
        val state = DeviceListState()
            .upsert(pc("id-1", "Living Room PC"))
            .upsertManual("192.168.1.20", 47840)

        val entry = state.devices().single()
        assertEquals("Living Room PC", entry.pc.name)
        assertEquals("id-1", entry.pc.instanceId)
    }

    @Test
    fun `a discovered advertisement merges with a manually added PC at the same address`() {
        val state = DeviceListState()
            .upsertManual("192.168.1.20", 47840)
            .upsert(pc("id-1", "Living Room PC"))

        val entry = state.devices().single()
        assertEquals("Living Room PC", entry.pc.name)
        assertEquals("id-1", entry.pc.instanceId)
    }

    // --- Issue #19: A2 two sections ---

    private fun pairedDevice(
        name: String,
        id: Byte = 3,
        host: String? = "192.168.1.20",
        port: Int? = 47840,
        lastUsedAtMs: Long? = null,
        createdAtMs: Long = 1_000L,
    ) = PairedDevice(
        deviceId = ByteArray(32) { id },
        displayName = name,
        pcFp = ByteArray(32) { 7 },
        movementKey = ByteArray(32) { 8 },
        createdAtMs = createdAtMs,
        host = host,
        port = port,
        lastUsedAtMs = lastUsedAtMs,
    )

    @Test
    fun `paired devices appear offline when nothing is discovered`() {
        val state = DeviceListState().applyPaired(listOf(pairedDevice("Living Room PC")))

        val paired = state.paired()
        assertEquals(1, paired.size)
        assertEquals("Living Room PC", paired.single().pc.name)
        assertFalse(paired.single().isOnline)
        assertTrue(state.discovered().isEmpty())
        assertEquals(paired, state.devices())
    }

    @Test
    fun `a discovered paired pc appears once under paired and never under discovered`() {
        val state = DeviceListState()
            .applyPaired(listOf(pairedDevice("Stored name", lastUsedAtMs = 5_000L)))
            .upsert(pc("id-1", "Advertised name"))

        val paired = state.paired()
        assertEquals(1, paired.size)
        assertTrue(paired.single().isOnline)
        assertEquals("Stored name", paired.single().pc.name)
        assertTrue(state.discovered().isEmpty())
        assertEquals(1, state.devices().size)
    }

    @Test
    fun `applying paired after discovery marks the row and keeps it online`() {
        val state = DeviceListState()
            .upsert(pc("id-1", "Advertised name"))
            .applyPaired(listOf(pairedDevice("Stored name")))

        val paired = state.paired()
        assertEquals(1, paired.size)
        assertTrue(paired.single().isOnline)
        assertEquals("Stored name", paired.single().pc.name)
        assertTrue(state.discovered().isEmpty())
    }

    @Test
    fun `paired section is last used first including offline rows`() {
        val state = DeviceListState().applyPaired(
            listOf(
                pairedDevice("Older", id = 4, host = "192.168.1.21", lastUsedAtMs = 1_000L),
                pairedDevice("Newer", id = 5, host = "192.168.1.22", lastUsedAtMs = 9_000L),
                pairedDevice("Never used", id = 6, host = "192.168.1.23", lastUsedAtMs = null, createdAtMs = 2_000L),
            ),
        )

        assertEquals(
            listOf("Newer", "Older", "Never used"),
            state.paired().map { it.pc.name },
        )
    }

    @Test
    fun `discovered section holds unpaired pcs only`() {
        val state = DeviceListState()
            .upsert(pc("id-1", "Paired PC"))
            .upsert(pc("id-2", "Other PC"))
            .applyPaired(listOf(pairedDevice("Stored name")))

        assertEquals(listOf("Stored name"), state.paired().map { it.pc.name })
        assertEquals(listOf("Other PC"), state.discovered().map { it.pc.name })
    }

    @Test
    fun `a manual PC at a different address is a separate row`() {
        val state = DeviceListState()
            .upsertManual("192.168.1.20", 47840)
            .upsertManual("192.168.1.21", 47840)

        assertEquals(2, state.devices().size)
    }
}
