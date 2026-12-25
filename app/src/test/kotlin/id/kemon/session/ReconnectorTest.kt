package id.kemon.session

import id.kemon.discovery.DiscoveredPc
import id.kemon.pairing.PairedDevice
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconnectorTest {
    private fun device(host: String? = null, port: Int? = null) = PairedDevice(
        deviceId = ByteArray(32) { 1 },
        displayName = "Phone",
        pcFp = ByteArray(32) { 2 },
        movementKey = ByteArray(32) { 3 },
        createdAtMs = 1_000L,
        host = host,
        port = port,
    )

    private fun pc(host: String, port: Int = 47840) = DiscoveredPc(
        instanceId = "instance-$host",
        name = "PC $host",
        host = host,
        port = port,
        protocolVersion = 1,
    )

    private class OpenScript(
        val perCall: (host: String, port: Int) -> OpenOutcome,
    ) {
        val calls = mutableListOf<Pair<String, Int>>()
    }

    private fun session(): ControlSession {
        // The session object itself is opaque here; only its presence matters.
        val noopChannel = object : id.kemon.pairing.ControlChannel {
            override fun connect(host: String, port: Int) {}
            override fun peerCertificateDer(): ByteArray = ByteArray(0)
            override fun send(message: id.kemon.pairing.ControlMessage) {}
            override fun receive(): id.kemon.pairing.ControlMessage? = null
            override fun close() {}
        }
        return ControlSession(noopChannel)
    }

    @Test
    fun `the cached last-known address is targeted first`() = runBlocking {
        var resolved = false
        val script = OpenScript { _, _ -> OpenOutcome.Connected(session()) }
        val reconnector = Reconnector(
            resolve = { resolved = true; emptyList() },
            open = { host, port, _ -> script.calls.add(host to port); script.perCall(host, port) },
            clock = { 0L },
        )

        val result = reconnector.reconnect(device("192.168.1.20", 47840))

        assertTrue(result is ReconnectResult.Connected)
        assertEquals(listOf("192.168.1.20" to 47840), script.calls)
        assertTrue("mDNS resolution must not run when the cached address works", !resolved)
    }

    @Test
    fun `a failed cached address falls back to mdns re-resolution`() = runBlocking {
        var resolved = false
        val script = OpenScript { host, _ ->
            if (host == "192.168.1.20") OpenOutcome.Unreachable else OpenOutcome.Connected(session())
        }
        val reconnector = Reconnector(
            resolve = {
                resolved = true
                // The PC moved while the Phone was away; the same instance name
                // now resolves at a new address.
                listOf(pc("192.168.1.99"))
            },
            open = { host, port, _ -> script.calls.add(host to port); script.perCall(host, port) },
            clock = { 0L },
        )

        val result = reconnector.reconnect(device("192.168.1.20", 47840))

        assertTrue(result is ReconnectResult.Connected)
        assertTrue(resolved)
        assertEquals(
            listOf("192.168.1.20" to 47840, "192.168.1.99" to 47840),
            script.calls,
        )
    }

    @Test
    fun `mdns candidates with the wrong certificate are skipped`() = runBlocking {
        val script = OpenScript { host, _ ->
            if (host == "10.0.0.5") OpenOutcome.WrongPc else OpenOutcome.Connected(session())
        }
        val reconnector = Reconnector(
            resolve = { listOf(pc("10.0.0.5"), pc("10.0.0.6")) },
            open = { host, port, _ -> script.calls.add(host to port); script.perCall(host, port) },
            clock = { 0L },
        )

        val result = reconnector.reconnect(device())

        assertTrue(result is ReconnectResult.Connected)
        assertEquals(listOf("10.0.0.5" to 47840, "10.0.0.6" to 47840), script.calls)
    }

    @Test
    fun `a phone without a cached address resolves straight away`() = runBlocking {
        var resolved = false
        val script = OpenScript { _, _ -> OpenOutcome.Unreachable }
        val reconnector = Reconnector(
            resolve = { resolved = true; listOf(pc("10.0.0.7")) },
            open = { host, port, _ -> script.calls.add(host to port); script.perCall(host, port) },
            clock = { 0L },
        )

        val result = reconnector.reconnect(device())

        assertTrue(result is ReconnectResult.Failed)
        assertEquals("unreachable", (result as ReconnectResult.Failed).reason)
        assertTrue(resolved)
    }

    @Test
    fun `an exhausted budget fails without resolving or opening`() = runBlocking {
        var resolved = false
        val script = OpenScript { _, _ -> OpenOutcome.Connected(session()) }
        var time = 0L
        val reconnector = Reconnector(
            resolve = { resolved = true; listOf(pc("10.0.0.8")) },
            open = { host, port, _ -> script.calls.add(host to port); script.perCall(host, port) },
            clock = { time += 10_000L; time },
        )

        // The clock jumps past the five-second budget, so no candidate may
        // be opened and no mDNS resolution may run.
        val result = reconnector.reconnect(device("192.168.1.20", 47840))

        assertTrue(result is ReconnectResult.Failed)
        assertEquals("budget-exhausted", (result as ReconnectResult.Failed).reason)
        assertTrue(script.calls.isEmpty())
        assertTrue(!resolved)
    }

    @Test
    fun `every failure reports the last candidate's reason`() = runBlocking {
        // Issue #24: a not-paired refusal no longer surfaces as a generic
        // failure — it is the Revoked outcome (see the dedicated tests).
        // Other rejections keep reporting their reason.
        val script = OpenScript { _, _ -> OpenOutcome.Rejected("paused") }
        val reconnector = Reconnector(
            resolve = { listOf(pc("10.0.0.9")) },
            open = { host, port, _ -> script.calls.add(host to port); script.perCall(host, port) },
            clock = { 0L },
        )

        val result = reconnector.reconnect(device())

        assertEquals(ReconnectResult.Failed("rejected:paused"), result)
    }

    @Test
    fun `a not-paired refusal aborts the round without trying further candidates`() = runBlocking {
        // Issue #24 (Q21): the refusal names the expected PC's fingerprint
        // (SessionClient already gated it), so another candidate cannot
        // rescue this entry — retrying it would loop in Waiting forever.
        val script = OpenScript { _, _ -> OpenOutcome.Rejected("not-paired") }
        val reconnector = Reconnector(
            resolve = { listOf(pc("10.0.0.5"), pc("10.0.0.6")) },
            open = { host, port, _ -> script.calls.add(host to port); script.perCall(host, port) },
            clock = { 0L },
        )

        val result = reconnector.reconnect(device())

        assertEquals(ReconnectResult.Revoked, result)
        assertEquals(
            "only the first candidate may be tried once the PC itself refused",
            listOf("10.0.0.5" to 47840),
            script.calls,
        )
    }

    @Test
    fun `a not-paired refusal from the cached address skips mdns entirely`() = runBlocking {
        var resolved = false
        val script = OpenScript { _, _ -> OpenOutcome.Rejected("not-paired") }
        val reconnector = Reconnector(
            resolve = { resolved = true; listOf(pc("10.0.0.7")) },
            open = { host, port, _ -> script.calls.add(host to port); script.perCall(host, port) },
            clock = { 0L },
        )

        val result = reconnector.reconnect(device("192.168.1.20", 47840))

        assertEquals(ReconnectResult.Revoked, result)
        assertEquals(listOf("192.168.1.20" to 47840), script.calls)
        assertTrue("mDNS must not run after an explicit refusal", !resolved)
    }

    @Test
    fun `an unreachable pc never aborts the round`() = runBlocking {
        // Issue #24 (Q21) counter-case: a merely unreachable PC (agent
        // stopped, Wi-Fi off) keeps the entry intact in Reconnecting — only
        // an explicit not-paired refusal from the expected PC aborts.
        val script = OpenScript { host, _ ->
            if (host == "192.168.1.20") OpenOutcome.Unreachable else OpenOutcome.WrongPc
        }
        val reconnector = Reconnector(
            resolve = { listOf(pc("10.0.0.8")) },
            open = { host, port, _ -> script.calls.add(host to port); script.perCall(host, port) },
            clock = { 0L },
        )

        val result = reconnector.reconnect(device("192.168.1.20", 47840))

        assertEquals(ReconnectResult.Failed("wrong-pc"), result)
        assertEquals(
            listOf("192.168.1.20" to 47840, "10.0.0.8" to 47840),
            script.calls,
        )
    }
}
