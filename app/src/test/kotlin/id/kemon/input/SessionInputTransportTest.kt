package id.kemon.input

import id.kemon.pairing.ControlChannel
import id.kemon.pairing.ControlMessage
import id.kemon.session.ControlSession
import id.kemon.settings.SettingsStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramSocket

class SessionInputTransportTest {
    private val sent = mutableListOf<ControlMessage>()
    private var now = 0L

    private val channel = object : ControlChannel {
        override fun connect(host: String, port: Int) {}
        override fun peerCertificateDer(): ByteArray = ByteArray(0)
        override fun send(message: ControlMessage) { sent += message }
        override fun receive(): ControlMessage? = null
        override fun close() {}
    }

    private class FakeSettings(var invert: Boolean) : SettingsStore {
        override var invertScroll: Boolean
            get() = invert
            set(value) { invert = value }
    }

    private fun transport(settings: FakeSettings): Pair<SessionInputTransport, UdpMovementSender> {
        val sender = UdpMovementSender(
            host = "127.0.0.1",
            port = 1,
            key = ByteArray(32),
            epoch = 7,
            clock = { now },
            nonce = { ByteArray(12) { it.toByte() } },
            socketFactory = { DatagramSocket() },
        )
        return SessionInputTransport(sender, ControlSession(channel, 7), settings) to sender
    }

    /** Flush, then flush again with the clock past the rate limit. */
    private fun flushAll(sender: UdpMovementSender): List<MovementPacket> {
        val packets = mutableListOf<MovementPacket>()
        repeat(2) {
            sender.batcher.flush()?.let(packets::add)
            now += 1000
        }
        return packets
    }

    @Test
    fun `movement batches into the sender`() {
        val (t, sender) = transport(FakeSettings(invert = false))
        t.move(3, 4)
        t.move(1, 1)
        assertEquals(listOf(MovementPacket(7, 0, 4, 5, 0)), flushAll(sender))
        t.close()
    }

    @Test
    fun `natural scrolling maps downward travel to downward wheel units`() {
        val (t, sender) = transport(FakeSettings(invert = false))
        // 48px of two-finger travel = one notch = 120 wheel units.
        t.scroll(48)
        assertEquals(listOf(MovementPacket(7, 0, 0, 0, scroll = -120)), flushAll(sender))
        t.close()
    }

    @Test
    fun `the persisted invert setting flips the scroll direction live`() {
        val settings = FakeSettings(invert = false)
        val (t, sender) = transport(settings)

        t.scroll(48)
        assertEquals(-120, flushAll(sender).single().scroll)

        settings.invert = true // toggled in Settings, mid-Session
        t.scroll(48)
        assertEquals(120, flushAll(sender).single().scroll)
        t.close()
    }

    @Test
    fun `scroll travel that rounds to zero sends nothing`() {
        val (t, sender) = transport(FakeSettings(invert = false))
        t.scroll(0)
        assertEquals(emptyList<MovementPacket>(), flushAll(sender))
        t.close()
    }

    @Test
    fun `clicks travel on the control channel as kind-tagged json payloads`() {
        val (t, _) = transport(FakeSettings(invert = false))
        t.mouseButton(MouseButton.Left, down = true)
        t.mouseButton(MouseButton.Left, down = false)
        t.mouseButton(MouseButton.Right, down = true)
        t.mouseButton(MouseButton.Right, down = false)

        assertEquals(4, sent.size)
        sent.forEach { message ->
            assertTrue(message is ControlMessage.Input)
        }
        assertEquals(
            listOf("left", "left", "right", "right"),
            sent.map { JSONObject((it as ControlMessage.Input).payload).getString("button") },
        )
        assertEquals(
            listOf(true, false, true, false),
            sent.map { JSONObject((it as ControlMessage.Input).payload).getBoolean("down") },
        )
        sent.forEach { message ->
            assertEquals("mouse", JSONObject((message as ControlMessage.Input).payload).getString("kind"))
        }
    }
}