package id.kemon.input

import id.kemon.session.ControlSession
import id.kemon.settings.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * FR-05: what the touchpad UI writes input through — the live Session's
 * sender. The Session service publishes the current one; `null` transport
 * (not connected) is simply ignored by the UI.
 *
 * Implementations may be called from the UI thread, so no method may touch
 * the network on the calling thread: [move]/[scroll] only batch (the
 * service's IO tick flushes the UDP channel), [mouseButton] only queues.
 */
interface InputTransport {
    /** Relative cursor movement in pixels; batched and flushed per frame. */
    fun move(dx: Int, dy: Int)

    /** Two-finger scroll travel in pixels, positive = fingers down. */
    fun scroll(rawDy: Int)

    /** Clicks on the reliable control channel, never on UDP. */
    fun mouseButton(button: MouseButton, down: Boolean)

    /**
     * FR-07: committed keyboard text (Unicode, including emoji) on the
     * reliable control channel. [deleteBefore] grapheme clusters are
     * deleted on the PC first (local backspace / autocorrect replacement).
     * The text must never be logged or stored on either device.
     */
    fun text(text: String, deleteBefore: Int)

    /**
     * FR-08: a special-key press or release (key code, layout-independent)
     * on the reliable control channel.
     */
    fun specialKey(key: SpecialKey, down: Boolean)

    /**
     * FR-09: a modifier press or release (Ctrl, Alt, Shift, Win/Super) as
     * a key code on the reliable control channel. Held on the PC inside
     * the Session until its release or connection loss (SPEC section 8).
     */
    fun modifier(modifier: Modifier, down: Boolean)

    /**
     * FR-09: one ASCII letter key (`a`-`z`) press or release — the partner
     * of a combination such as Ctrl+C, sent while a modifier is active so
     * the PC combines the two. A key code, never text (SPEC section 5).
     */
    fun letter(letter: Char, down: Boolean)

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
 *
 * Clicks (press and release) never touch the socket from the calling thread:
 * Android rejects network I/O there, which is exactly why taps and the
 * on-screen buttons were silently dead before. [mouseButton] only enqueues;
 * a single drainer coroutine on [dispatcher] sends, so
 *
 * - no control-channel write happens on the caller (UI) thread, and
 * - the FIFO queue plus the one drainer keep press-before-release order.
 *
 * Sends inside [ControlSession] stay serialised with the heartbeat loop by
 * its send lock; a click can interleave between a heartbeat send and its
 * reply (the agent handles each line independently) but never consumes a
 * heartbeat reply, because only the heartbeat thread reads the channel.
 */
class SessionInputTransport(
    private val sender: UdpMovementSender,
    private val control: ControlSession,
    private val settings: SettingsStore,
    /** Where click sends run; never the main thread. */
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    /**
     * A failed control-channel send surfaces here — a broken control channel
     * must be visible during development and testing, not swallowed. The
     * default prints to stderr; the Session service logs it. The failure
     * carries only the transport error, never any typed text (SPEC §12).
     */
    private val onSendFailure: (Throwable) -> Unit = { error ->
        System.err.println("KemonSession: input send failed: $error")
    },
) : InputTransport {
    /** One reliable-channel send, in enqueue order (clicks and text alike). */
    private sealed interface ControlInput {
        data class Click(val button: MouseButton, val down: Boolean) : ControlInput

        // Typed text must never reach a log (SPEC section 12): redact toString.
        data class Text(val text: String, val deleteBefore: Int) : ControlInput {
            override fun toString(): String =
                "Text(text=<redacted>, deleteBefore=$deleteBefore)"
        }

        data class Key(val key: SpecialKey, val down: Boolean) : ControlInput

        /** FR-09: a modifier press or release. Named `ModifierInput` so the
         *  [Modifier] enum stays resolvable inside this class. */
        data class ModifierInput(val modifier: Modifier, val down: Boolean) : ControlInput

        /** FR-09: one ASCII letter key press or release. */
        data class Letter(val letter: Char, val down: Boolean) : ControlInput
    }

    private val inputs = Channel<ControlInput>(Channel.UNLIMITED)
    private val drainerScope = CoroutineScope(SupervisorJob() + dispatcher)
    private val drainer = drainerScope.launch {
        for (input in inputs) {
            try {
                when (input) {
                    is ControlInput.Click -> control.mouseButton(input.button, input.down)
                    is ControlInput.Text -> control.text(input.text, input.deleteBefore)
                    is ControlInput.Key -> control.specialKey(input.key, input.down)
                    is ControlInput.ModifierInput -> control.modifier(input.modifier, input.down)
                    is ControlInput.Letter -> control.letter(input.letter, input.down)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                onSendFailure(error)
            }
        }
    }

    override fun move(dx: Int, dy: Int) {
        sender.batcher.move(dx, dy)
    }

    override fun scroll(rawDy: Int) {
        val wheel = ScrollDirection.verticalWheelUnits(rawDy, settings.invertScroll)
        if (wheel != 0) sender.batcher.scroll(wheel)
    }

    /** Enqueue only; the drainer sends off the calling thread. Order kept. */
    override fun mouseButton(button: MouseButton, down: Boolean) {
        inputs.trySend(ControlInput.Click(button, down))
    }

    /** Enqueue only; the drainer sends off the calling thread. Order kept. */
    override fun specialKey(key: SpecialKey, down: Boolean) {
        inputs.trySend(ControlInput.Key(key, down))
    }

    /** Enqueue only; the drainer sends off the calling thread. Order kept. */
    override fun modifier(modifier: Modifier, down: Boolean) {
        inputs.trySend(ControlInput.ModifierInput(modifier, down))
    }

    /** Enqueue only; the drainer sends off the calling thread. Order kept. */
    override fun letter(letter: Char, down: Boolean) {
        inputs.trySend(ControlInput.Letter(letter, down))
    }

    /** Enqueue only; an empty edit (nothing deleted, nothing inserted) sends nothing. */
    override fun text(text: String, deleteBefore: Int) {
        val deletes = deleteBefore.coerceAtLeast(0)
        if (text.isEmpty() && deletes == 0) return
        inputs.trySend(ControlInput.Text(text, deletes))
    }

    override fun close() {
        // Cancel the drainer first; the agent releases held buttons on the
        // Session ending anyway (SPEC section 8), so in-flight clicks are
        // not worth flushing — a new Session starts with no held state.
        drainer.cancel()
        inputs.close()
        sender.close()
    }
}
