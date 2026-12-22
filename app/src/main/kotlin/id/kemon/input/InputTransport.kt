package id.kemon.input

import id.kemon.session.ControlSession
import id.kemon.settings.SettingsStore
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * FR-05: what the touchpad UI writes input through — the live Session's
 * sender. The Session service publishes the current one; `null` transport
 * (not connected) is simply ignored by the UI.
 */
interface InputTransport {
    /** Relative cursor movement in pixels; batched and flushed per frame. */
    fun move(dx: Int, dy: Int)

    /** Two-finger scroll travel in pixels, positive = fingers down. */
    fun scroll(rawDy: Int)

    /** Clicks on the reliable control channel, never on UDP. */
    fun mouseButton(button: MouseButton, down: Boolean)

    fun close()
}

/**
 * Two-finger travel → wheel units. One wheel notch ([WHEEL_DELTA]) per
 * [PX_PER_NOTCH] px. Natural scrolling is the default: dragging down
 * scrolls down (negative wheel units); the persisted invert setting flips
 * the direction (the toggle in the 1.0 settings subset, SPEC section 11).
 */
object ScrollDirection {
    const val WHEEL_DELTA = 120
    const val PX_PER_NOTCH = 48

    fun verticalWheelUnits(rawDy: Int, inverted: Boolean): Int {
        val down = rawDy * WHEEL_DELTA / PX_PER_NOTCH
        return if (inverted) down else -down
    }
}

/**
 * Sends the batched movement datagrams over the encrypted UDP channel. The
 * key is the per-Paired-Device `movementKey` from the pairing; the epoch is
 * the one the PC returned in `resume_result`. Not thread-safe by itself:
 * the batcher is written from the UI thread, the flush tick runs on the
 * service's IO dispatcher, and only the tick sends.
 */
class UdpMovementSender(
    host: String,
    private val port: Int,
    private val key: ByteArray,
    epoch: Long,
    clock: () -> Long = { System.currentTimeMillis() },
    private val nonce: () -> ByteArray = MovementCrypto::randomNonce,
    socketFactory: () -> DatagramSocket = { DatagramSocket() },
) : AutoCloseable {
    private val socket = socketFactory()
    private val address = InetAddress.getByName(host)

    /** Deltas accumulate here between flush ticks. */
    val batcher = MovementBatcher(epoch, clock)

    /**
     * Send one datagram if a batch is pending and the rate limit allows.
     * Returns true when a datagram left. Sending is fire-and-forget: a lost
     * datagram is never re-sent (the next one carries fresh deltas only).
     */
    fun flushOnce(): Boolean {
        val packet = batcher.flush() ?: return false
        val datagram = MovementCrypto.encrypt(key, packet, nonce())
        socket.send(DatagramPacket(datagram, datagram.size, address, port))
        return true
    }

    override fun close() {
        socket.close()
    }
}

/**
 * The live Session's [InputTransport]: movement and scroll on the encrypted
 * UDP channel, clicks on the control channel, scroll inversion from the
 * persisted settings read at each scroll.
 */
class SessionInputTransport(
    private val sender: UdpMovementSender,
    private val control: ControlSession,
    private val settings: SettingsStore,
) : InputTransport {
    override fun move(dx: Int, dy: Int) {
        sender.batcher.move(dx, dy)
    }

    override fun scroll(rawDy: Int) {
        val wheel = ScrollDirection.verticalWheelUnits(rawDy, settings.invertScroll)
        if (wheel != 0) sender.batcher.scroll(wheel)
    }

    override fun mouseButton(button: MouseButton, down: Boolean) {
        // Never let a dead control channel crash a gesture; a failed send
        // means the Session is dead and the reconnect path takes over.
        runCatching { control.mouseButton(button, down) }
    }

    override fun close() {
        sender.close()
    }
}