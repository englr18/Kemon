package id.kemon.input

import id.kemon.session.ControlSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/**
 * FR-05: the sender half of the encrypted UDP movement channel, exercised
 * over real localhost sockets — encrypt with the paired movement key, send,
 * and the datagram that arrives decrypts with the same key (the agent's
 * receiver runs the same construction, pinned by the cross-platform vector
 * in [MovementPacketTest]).
 */
class UdpMovementSenderTest {
    private val key = ByteArray(32) { (it * 3 + 1).toByte() }
    private var now = 0L

    @Test
    fun `datagrams reach the agent port and decrypt back to their packets`() {
        val receiver = DatagramSocket(0, InetAddress.getLoopbackAddress())
        receiver.soTimeout = 2_000
        try {
            val sender = UdpMovementSender(
                host = InetAddress.getLoopbackAddress().hostAddress ?: "127.0.0.1",
                port = receiver.localPort,
                key = key,
                epoch = 99,
                clock = { now },
            )
            // The transport owns the sender; closing it closes the sender.
            val transport = SessionInputTransport(sender, fakeControl(), fakeSettings())
            try {
                // Two frames of movement plus a scroll, batched per frame.
                transport.move(10, -3)
                transport.scroll(48)
                assertTrue(sender.flushOnce())

                val packet = MovementCrypto.decrypt(key, receiver.receiveDatagram())!!
                assertEquals(99L, packet.epoch)
                assertEquals(0L, packet.seq)
                assertEquals(10, packet.dx)
                assertEquals(-3, packet.dy)
                assertEquals(-120, packet.scroll)

                // Nothing pending: no datagram until the next deltas arrive.
                now += 1000
                assertFalse(sender.flushOnce())

                transport.move(4, 4)
                now += 1000
                assertTrue(sender.flushOnce())
                val next = MovementCrypto.decrypt(key, receiver.receiveDatagram())!!
                assertEquals(1L, next.seq)
                assertEquals(4, next.dx)
                assertEquals(4, next.dy)
                assertEquals(0, next.scroll)
            } finally {
                transport.close()
            }
        } finally {
            receiver.close()
        }
    }

    @Test
    fun `rate limiting keeps the sender inside 120 datagrams per second`() {
        val receiver = DatagramSocket(0, InetAddress.getLoopbackAddress())
        receiver.soTimeout = 100
        try {
            val sender = UdpMovementSender(
                host = InetAddress.getLoopbackAddress().hostAddress ?: "127.0.0.1",
                port = receiver.localPort,
                key = key,
                epoch = 1,
                clock = { now },
            )
            try {
                var sent = 0
                // A tick every millisecond for one second, each with a delta.
                for (tick in 0 until 1_000) {
                    now = tick.toLong()
                    sender.batcher.move(1, 0)
                    if (sender.flushOnce()) sent++
                }
                assertTrue("sent $sent/second", sent in 60..120)
                // Drain: everything the rate limit held back was in the last
                // datagrams, so the received travel still sums to 1000.
                var travel = 0
                var received = 0
                while (true) {
                    val datagram = try {
                        receiver.receiveDatagram()
                    } catch (_: SocketTimeoutException) {
                        break
                    }
                    val packet = MovementCrypto.decrypt(key, datagram) ?: break
                    travel += packet.dx
                    received++
                }
                assertEquals(1_000, travel)
                assertEquals(sent, received)
            } finally {
                sender.close()
            }
        } finally {
            receiver.close()
        }
    }

    private fun DatagramSocket.receiveDatagram(): ByteArray {
        val buffer = ByteArray(MovementCrypto.DATAGRAM_LEN + 64)
        val packet = DatagramPacket(buffer, buffer.size)
        receive(packet)
        return packet.data.copyOf(packet.length)
    }

    private fun fakeControl(): ControlSession {
        val channel = object : id.kemon.pairing.ControlChannel {
            override fun connect(host: String, port: Int) {}
            override fun peerCertificateDer(): ByteArray = ByteArray(0)
            override fun send(message: id.kemon.pairing.ControlMessage) {}
            override fun receive(): id.kemon.pairing.ControlMessage? = null
            override fun close() {}
        }
        return ControlSession(channel, 1)
    }

    private fun fakeSettings(): id.kemon.settings.SettingsStore =
        object : id.kemon.settings.SettingsStore {
            override var invertScroll: Boolean = false
        }
}