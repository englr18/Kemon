package id.kemon.discovery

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

    @Test
    fun `a lost service stays in the list as offline and becomes online again on upsert`() {
        val lost = DeviceListState().upsert(pc("id-1", "PC")).markLost("id-1")

        assertEquals(1, lost.devices().size)
        assertFalse(lost.devices().single().isOnline)

        val found = lost.upsert(pc("id-1", "PC"))
        assertTrue(found.devices().single().isOnline)
    }

    @Test
    fun `losing an unknown instance is a no-op`() {
        val initial = DeviceListState().upsert(pc("id-1", "PC"))
        assertEquals(initial, initial.markLost("unknown"))
    }

    @Test
    fun `devices are ordered last used first then paired then online then name`() {
        val used = DeviceListEntry(pc("a", "A"), lastUsedAtMs = 2_000L)
        val paired = DeviceListEntry(pc("b", "B"), isPaired = true)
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
}
