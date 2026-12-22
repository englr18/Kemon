package id.kemon.input

import id.kemon.pairing.ControlChannel
import id.kemon.pairing.ControlMessage
import id.kemon.session.ControlSession
import id.kemon.settings.SettingsStore
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

class SessionInputTransportTest {
    /** Every control-channel send, with the thread it happened on. */
    private val sent = CopyOnWriteArrayList<Pair<ControlMessage, Thread>>()
    private var now = 0L

    private val channel = object : ControlChannel {
        override fun connect(host: String, port: Int) {}
        override fun peerCertificateDer(): ByteArray = ByteArray(0)
        override fun send(message: ControlMessage) { sent += message to Thread.currentThread() }
        override fun receive(): ControlMessage? = null
        override fun close() {}
    }

    private class FakeSettings(var invert: Boolean) : SettingsStore {
        override var invertScroll: Boolean
            get() = invert
            set(value) { invert = value }
    }

    private fun sender(): UdpMovementSender = UdpMovementSender(
        host = "127.0.0.1",
        port = 1,
        key = ByteArray(32),
        epoch = 7,
        clock = { now },
        nonce = { ByteArray(12) { it.toByte() } },
        socketFactory = { DatagramSocket() },
    )

    /** Flush, then flush again with the clock past the rate limit. */
    private fun flushAll(sender: UdpMovementSender): List<MovementPacket> {
        val packets = mutableListOf<MovementPacket>()
        repeat(2) {
            sender.batcher.flush()?.let(packets::add)
            now += 1000
        }
        return packets
    }

    private fun awaitSent(count: Int) {
        runBlocking {
            withTimeout(5_000) {
                while (sent.size < count) delay(10)
            }
        }
    }

    @Test
    fun `movement batches into the sender`() {
        val sender = sender()
        val t = SessionInputTransport(sender, ControlSession(channel, 7), FakeSettings(invert = false))
        try {
            t.move(3, 4)
            t.move(1, 1)
            assertEquals(listOf(MovementPacket(7, 0, 4, 5, 0)), flushAll(sender))
        } finally {
            t.close()
        }
    }

    @Test
    fun `natural scrolling maps downward travel to downward wheel units`() {
        val sender = sender()
        val t = SessionInputTransport(sender, ControlSession(channel, 7), FakeSettings(invert = false))
        try {
            // 48px of two-finger travel = one notch = 120 wheel units.
            t.scroll(48)
            assertEquals(listOf(MovementPacket(7, 0, 0, 0, scroll = -120)), flushAll(sender))
        } finally {
            t.close()
        }
    }

    @Test
    fun `the persisted invert setting flips the scroll direction live`() {
        val settings = FakeSettings(invert = false)
        val sender = sender()
        val t = SessionInputTransport(sender, ControlSession(channel, 7), settings)
        try {
            t.scroll(48)
            assertEquals(-120, flushAll(sender).single().scroll)

            settings.invert = true // toggled in Settings, mid-Session
            t.scroll(48)
            assertEquals(120, flushAll(sender).single().scroll)
        } finally {
            t.close()
        }
    }

    @Test
    fun `scroll travel that rounds to zero sends nothing`() {
        val sender = sender()
        val t = SessionInputTransport(sender, ControlSession(channel, 7), FakeSettings(invert = false))
        try {
            t.scroll(0)
            assertEquals(emptyList<MovementPacket>(), flushAll(sender))
        } finally {
            t.close()
        }
    }

    @Test
    fun `clicks travel on the control channel as kind-tagged json payloads`() {
        val t = SessionInputTransport(sender(), ControlSession(channel, 7), FakeSettings(invert = false))
        try {
            t.mouseButton(MouseButton.Left, down = true)
            t.mouseButton(MouseButton.Left, down = false)
            t.mouseButton(MouseButton.Right, down = true)
            t.mouseButton(MouseButton.Right, down = false)

            awaitSent(4)
            val payloads = sent.map { JSONObject((it.first as ControlMessage.Input).payload) }
            assertEquals(
                listOf("mouse", "mouse", "mouse", "mouse"),
                payloads.map { it.getString("kind") },
            )
            assertEquals(
                listOf("left", "left", "right", "right"),
                payloads.map { it.getString("button") },
            )
            assertEquals(
                listOf(true, false, true, false),
                payloads.map { it.getBoolean("down") },
            )
        } finally {
            t.close()
        }
    }

    /**
     * The FR-05 manual-test regression: taps and the on-screen buttons were
     * dead on a real phone because the transport wrote the TLS socket from
     * the UI thread (Android rejects network I/O there) and swallowed the
     * exception. Clicks must be sent off the calling thread, and press must
     * reach the wire before its release.
     */
    @Test
    fun `mouse buttons are sent off the calling thread and press before release`() {
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "click-writer").apply { isDaemon = true }
        }
        val dispatcher = executor.asCoroutineDispatcher()
        val failures = CopyOnWriteArrayList<Throwable>()
        val sender = sender()
        val t = SessionInputTransport(
            sender = sender,
            control = ControlSession(channel, 7),
            settings = FakeSettings(invert = false),
            dispatcher = dispatcher,
            onSendFailure = failures::add,
        )
        try {
            val caller = Thread.currentThread()
            t.mouseButton(MouseButton.Left, down = true)
            t.mouseButton(MouseButton.Left, down = false)
            t.mouseButton(MouseButton.Right, down = true)
            t.mouseButton(MouseButton.Right, down = false)

            // The sends are asynchronous; wait for all four to land.
            awaitSent(4)

            // Every send left the calling (UI) thread…
            sent.take(4).forEach { (_, thread) ->
                assertNotEquals(caller, thread)
            }
            // …from exactly one drainer thread…
            assertEquals(1, sent.take(4).map { it.second }.toSet().size)
            // …in FIFO order, press before release.
            assertEquals(
                listOf("left" to true, "left" to false, "right" to true, "right" to false),
                sent.take(4).map { (message, _) ->
                    val payload = JSONObject((message as ControlMessage.Input).payload)
                    payload.getString("button") to payload.getBoolean("down")
                },
            )
            assertTrue(failures.isEmpty())
        } finally {
            t.close()
            executor.shutdown()
        }
    }

    /**
     * FR-07: committed text (letters, symbols, accented characters, emoji)
     * travels on the reliable control channel as a `kind:"text"` payload —
     * never as host keycodes, so the PC layout cannot change the result.
     * An edit that deletes first (autocorrect, local backspace) carries the
     * backspace count alongside the inserted text.
     */
    @Test
    fun `text travels on the control channel as a kind text payload`() {
        val t = SessionInputTransport(sender(), ControlSession(channel, 7), FakeSettings(invert = false))
        try {
            val caller = Thread.currentThread()
            t.text("café 😀!", deleteBefore = 0)
            t.text("u", deleteBefore = 1)

            awaitSent(2)
            val payloads = sent.map { JSONObject((it.first as ControlMessage.Input).payload) }
            assertEquals(listOf("text", "text"), payloads.map { it.getString("kind") })
            assertEquals("café 😀!", payloads[0].getString("text"))
            assertEquals(0, payloads[0].getInt("deleteBefore"))
            assertEquals("u", payloads[1].getString("text"))
            assertEquals(1, payloads[1].getInt("deleteBefore"))
            // Like clicks, text sends off the calling thread.
            sent.forEach { (_, thread) -> assertNotEquals(caller, thread) }
        } finally {
            t.close()
        }
    }

    @Test
    fun `an empty text edit sends nothing`() {
        val t = SessionInputTransport(sender(), ControlSession(channel, 7), FakeSettings(invert = false))
        try {
            t.text("", deleteBefore = 0)
            Thread.sleep(150)
            assertEquals(0, sent.size)
        } finally {
            t.close()
        }
    }

    /**
     * FR-08: special keys (key codes, layout-independent) travel on the
     * reliable control channel as `kind:"key"` payloads, off the calling
     * thread and in FIFO order, press before release like clicks.
     */
    @Test
    fun `special keys travel on the control channel as kind key payloads`() {
        val t = SessionInputTransport(sender(), ControlSession(channel, 7), FakeSettings(invert = false))
        try {
            val caller = Thread.currentThread()
            t.specialKey(SpecialKey.Escape, down = true)
            t.specialKey(SpecialKey.Escape, down = false)
            t.specialKey(SpecialKey.ArrowRight, down = true)
            t.specialKey(SpecialKey.ArrowRight, down = false)

            awaitSent(4)
            val payloads = sent.map { JSONObject((it.first as ControlMessage.Input).payload) }
            assertEquals(listOf("key", "key", "key", "key"), payloads.map { it.getString("kind") })
            assertEquals(
                listOf("escape", "escape", "arrowRight", "arrowRight"),
                payloads.map { it.getString("key") },
            )
            assertEquals(
                listOf(true, false, true, false),
                payloads.map { it.getBoolean("down") },
            )
            sent.forEach { (_, thread) -> assertNotEquals(caller, thread) }
        } finally {
            t.close()
        }
    }

    /**
     * FR-09: modifiers and letters travel the reliable control channel as
     * `kind:"key"` payloads — key codes, never text — off the calling
     * thread and in FIFO order with the other control input, so the
     * modifier press lands before the letter of its combination.
     */
    @Test
    fun `modifiers and letters travel on the control channel as kind key payloads`() {
        val t = SessionInputTransport(sender(), ControlSession(channel, 7), FakeSettings(invert = false))
        try {
            val caller = Thread.currentThread()
            // Ctrl+C: the modifier press, the letter press, its release,
            // then the modifier release — exactly the PC key state order.
            t.modifier(Modifier.Ctrl, down = true)
            t.letter('c', down = true)
            t.letter('c', down = false)
            t.modifier(Modifier.Ctrl, down = false)

            awaitSent(4)
            val payloads = sent.map { JSONObject((it.first as ControlMessage.Input).payload) }
            assertEquals(listOf("key", "key", "key", "key"), payloads.map { it.getString("kind") })
            assertEquals(
                listOf("ctrl", "c", "c", "ctrl"),
                payloads.map { it.getString("key") },
            )
            assertEquals(
                listOf(true, true, false, false),
                payloads.map { it.getBoolean("down") },
            )
            sent.forEach { (_, thread) -> assertNotEquals(caller, thread) }
        } finally {
            t.close()
        }
    }

    @Test
    fun `a failed click send surfaces instead of vanishing`() {
        val failing = object : ControlChannel {
            override fun connect(host: String, port: Int) {}
            override fun peerCertificateDer(): ByteArray = ByteArray(0)
            override fun send(message: ControlMessage) = throw java.io.IOException("control channel is dead")
            override fun receive(): ControlMessage? = null
            override fun close() {}
        }
        val failures = CopyOnWriteArrayList<Throwable>()
        val t = SessionInputTransport(
            sender = sender(),
            control = ControlSession(failing, 7),
            settings = FakeSettings(invert = false),
            onSendFailure = failures::add,
        )
        try {
            t.mouseButton(MouseButton.Left, down = true)
            t.mouseButton(MouseButton.Left, down = false)

            runBlocking {
                withTimeout(5_000) {
                    while (failures.size < 2) delay(10)
                }
            }
            // Both sends failed and both surfaced — the press failure did
            // not eat the release attempt either.
            assertEquals(2, failures.size)
            assertEquals("control channel is dead", failures.first().message)
        } finally {
            t.close()
        }
    }
}