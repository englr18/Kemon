package id.kemon.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DiscoveredPcParserTest {
    private val partyPopper = String(Character.toChars(0x1F389))

    private fun txt(
        name: String? = "Living Room PC",
        port: String? = "47840",
        version: String? = "1",
    ): Map<String, ByteArray?> = buildMap {
        if (name != null) put(DiscoveryProtocol.KEY_NAME, name.toByteArray(Charsets.UTF_8))
        if (port != null) put(DiscoveryProtocol.KEY_PORT, port.toByteArray(Charsets.UTF_8))
        if (version != null) put(DiscoveryProtocol.KEY_VERSION, version.toByteArray(Charsets.UTF_8))
    }

    @Test
    fun `parses all three advertised fields`() {
        val pc = DiscoveredPcParser.parse(
            instanceId = "Living Room PC._kemon._tcp.",
            host = "192.168.1.20",
            txt = txt(),
        )

        assertEquals(
            DiscoveredPc(
                instanceId = "Living Room PC._kemon._tcp.",
                name = "Living Room PC",
                host = "192.168.1.20",
                port = 47840,
                protocolVersion = 1,
            ),
            pc,
        )
    }

    @Test
    fun `rejects a record with no pc name`() {
        assertNull(DiscoveredPcParser.parse("id", "host", txt(name = null)))
        assertNull(DiscoveredPcParser.parse("id", "host", txt(name = "   ")))
    }

    @Test
    fun `rejects missing or invalid ports`() {
        assertNull(DiscoveredPcParser.parse("id", "host", txt(port = null)))
        assertNull(DiscoveredPcParser.parse("id", "host", txt(port = "not-a-port")))
        assertNull(DiscoveredPcParser.parse("id", "host", txt(port = "0")))
        assertNull(DiscoveredPcParser.parse("id", "host", txt(port = "70000")))
    }

    @Test
    fun `rejects unsupported or missing protocol versions`() {
        assertNull(DiscoveredPcParser.parse("id", "host", txt(version = null)))
        assertNull(DiscoveredPcParser.parse("id", "host", txt(version = "2")))
    }

    @Test
    fun `txt keys are case insensitive and values are utf8`() {
        val pc = DiscoveredPcParser.parse(
            instanceId = "id",
            host = "host",
            txt = mapOf(
                "NAME" to "PC Ruang Tamu $partyPopper".toByteArray(Charsets.UTF_8),
                "Port" to "1234".toByteArray(Charsets.UTF_8),
                "VER" to "1".toByteArray(Charsets.UTF_8),
            ),
        )

        assertEquals("PC Ruang Tamu $partyPopper", pc?.name)
        assertEquals(1234, pc?.port)
    }

    @Test
    fun `a key with no value is treated as missing`() {
        assertNull(DiscoveredPcParser.parse("id", "host", txt(port = null) + mapOf("port" to null)))
    }
}
