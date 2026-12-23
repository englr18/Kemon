package id.kemon.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * UX-SPEC section 3 (Q7/Q35/Q36/Q37, review fix 6, issue #20): the modifier
 * state model — finger-held momentary, one-shot armed, latched. Arming,
 * latching and unlatching send NO modifier press by themselves; the press
 * goes out only together with the key the modifier modifies.
 */
class ModifierKeysTest {

    /** Every down/up send, in order, for exact-sequence assertions. */
    private class Recorder {
        val events = mutableListOf<String>()
        val sendDown: (Modifier) -> Unit = { events += "down ${it.wireName}" }
        val sendUp: (Modifier) -> Unit = { events += "up ${it.wireName}" }
    }

    private var now = 0L
    private val rec = Recorder()
    private val keys = ModifierKeys(
        sendDown = rec.sendDown,
        sendUp = rec.sendUp,
        nowMs = { now },
    )

    /** A short tap. [downAt]/[upAt] are pinned literally (thresholds under test). */
    private fun tap(modifier: Modifier, downAt: Long, upAt: Long) {
        now = downAt
        keys.onDown(modifier)
        now = upAt
        keys.onUp(modifier)
    }

    // --- Finger-held (momentary) -------------------------------------------

    @Test
    fun `a finger hold sends down on touch and up on lift`() {
        now = 0
        keys.onDown(Modifier.Ctrl)
        assertEquals(ModifierState.Pressed, keys.stateOf(Modifier.Ctrl))
        assertEquals(setOf(Modifier.Ctrl), keys.active)
        assertEquals(listOf("down ctrl"), rec.events)

        // A deliberate hold alone may open Start on lift (physical-key behaviour).
        now = 1_000
        keys.onUp(Modifier.Ctrl)
        assertEquals(ModifierState.None, keys.stateOf(Modifier.Ctrl))
        assertEquals(emptySet<Modifier>(), keys.active)
        assertEquals(listOf("down ctrl", "up ctrl"), rec.events)
    }

    @Test
    fun `a second finger on a pressed modifier changes nothing`() {
        now = 0
        keys.onDown(Modifier.Win)
        // A repeat press for the same modifier is ignored: the PC already
        // holds it down.
        keys.onDown(Modifier.Win)
        assertEquals(setOf(Modifier.Win), keys.active)
        assertEquals(listOf("down win"), rec.events)
        // ...and one lift still releases it.
        now = 500
        keys.onUp(Modifier.Win)
        assertEquals(listOf("down win", "up win"), rec.events)
    }

    // --- One-shot (armed) ----------------------------------------------------

    @Test
    fun `a single tap arms the modifier and sends nothing further`() {
        tap(Modifier.Ctrl, 0, 100)
        assertEquals(ModifierState.Armed, keys.stateOf(Modifier.Ctrl))
        assertEquals(setOf(Modifier.Ctrl), keys.active)
        // The tap itself is a physical press+release (touch-down/lift);
        // arming sends nothing more. The armed press goes out only with
        // its modifying key (see the combination tests).
        assertEquals(listOf("down ctrl", "up ctrl"), rec.events)
        // No auto-cancel at the window: arming persists until consumed,
        // cancelled by a later tap, or the Keyboard is left (Q7/Q37).
        tap(Modifier.Ctrl, 10_000, 10_100)
        // The second tap came long after the 300 ms window: it is an
        // independent physical tap (AC6) whose quick lift re-arms... so
        // assert the end state after a long cancelling hold instead:
        assertEquals(ModifierState.Armed, keys.stateOf(Modifier.Ctrl))
    }

    @Test
    fun `a held press on an armed modifier cancels the arming`() {
        tap(Modifier.Ctrl, 0, 100)
        assertEquals(ModifierState.Armed, keys.stateOf(Modifier.Ctrl))
        // A long hold after the window: a deliberate momentary press, and
        // the arming is cancelled (not re-armed by the long lift).
        now = 10_000
        keys.onDown(Modifier.Ctrl)
        assertEquals(ModifierState.Pressed, keys.stateOf(Modifier.Ctrl))
        now = 11_000
        keys.onUp(Modifier.Ctrl)
        assertEquals(ModifierState.None, keys.stateOf(Modifier.Ctrl))
        assertEquals(emptySet<Modifier>(), keys.active)
        assertEquals(
            listOf("down ctrl", "up ctrl", "down ctrl", "up ctrl"),
            rec.events,
        )
    }

    @Test
    fun `a modifying key consumes all armed one-shots`() {
        tap(Modifier.Ctrl, 0, 100)
        tap(Modifier.Shift, 200, 300)

        val plan = keys.beginCombination()
        assertEquals(setOf(Modifier.Ctrl, Modifier.Shift), plan)
        keys.endCombination()
        assertEquals(ModifierState.None, keys.stateOf(Modifier.Ctrl))
        assertEquals(ModifierState.None, keys.stateOf(Modifier.Shift))
        assertEquals(emptySet<Modifier>(), keys.active)
        assertEquals(
            listOf(
                "down ctrl", "up ctrl", // arming taps (physical)
                "down shift", "up shift",
                "down ctrl", "down shift", // combination press
                "up ctrl", "up shift", // combination release
            ),
            rec.events,
        )
    }

    @Test
    fun `tapping an armed modifier after the window cancels it`() {
        tap(Modifier.Win, 0, 100)
        assertEquals(ModifierState.Armed, keys.stateOf(Modifier.Win))
        // Second tap down after 100+300 ms: independent tap (AC6) — it
        // cancels the arming on touch-down; its own quick lift re-arms as a
        // fresh first tap, so the observable end state is Armed again with
        // no double-tap latch. A following long-hold tap cancels for good.
        tap(Modifier.Win, 401, 500)
        assertEquals(ModifierState.Armed, keys.stateOf(Modifier.Win))
        assertEquals(
            listOf("down win", "up win", "down win", "up win"),
            rec.events,
        )
    }

    // --- Latched ---------------------------------------------------------------

    @Test
    fun `a double tap latches and the second tap sends no press`() {
        // First tap arms (physical press+release).
        tap(Modifier.Win, 0, 100)
        assertEquals(ModifierState.Armed, keys.stateOf(Modifier.Win))
        assertEquals(listOf("down win", "up win"), rec.events)

        // Second tap within 300 ms of the first tap lift (down at 400 ==
        // 100+300, the inclusive boundary) latches — and sends NOTHING:
        // double-tap Win must not open Start.
        tap(Modifier.Win, 400, 500)
        assertEquals(ModifierState.Latched, keys.stateOf(Modifier.Win))
        assertEquals(setOf(Modifier.Win), keys.active)
        assertEquals(listOf("down win", "up win"), rec.events)
    }

    @Test
    fun `a tap on a latched modifier unlatches without sending a press`() {
        tap(Modifier.Win, 0, 100)
        tap(Modifier.Win, 200, 300)
        assertEquals(ModifierState.Latched, keys.stateOf(Modifier.Win))

        tap(Modifier.Win, 1_000, 1_100)
        assertEquals(ModifierState.None, keys.stateOf(Modifier.Win))
        assertEquals(emptySet<Modifier>(), keys.active)
        // Only the first arming tap ever pressed.
        assertEquals(listOf("down win", "up win"), rec.events)
    }

    @Test
    fun `two taps more than 300ms apart after the first lift do not latch`() {
        tap(Modifier.Ctrl, 0, 100)
        assertEquals(ModifierState.Armed, keys.stateOf(Modifier.Ctrl))
        // 301 ms after the first lift: two independent taps (AC6), no latch.
        tap(Modifier.Ctrl, 401, 500)
        assertEquals(ModifierState.Armed, keys.stateOf(Modifier.Ctrl))
        assertEquals(
            listOf("down ctrl", "up ctrl", "down ctrl", "up ctrl"),
            rec.events,
        )
        // A third tap within 300 ms of the second lift DOES latch.
        tap(Modifier.Ctrl, 600, 700)
        assertEquals(ModifierState.Latched, keys.stateOf(Modifier.Ctrl))
        assertEquals(4, rec.events.size)
    }

    @Test
    fun `a latched modifier persists across combinations`() {
        tap(Modifier.Ctrl, 0, 100)
        tap(Modifier.Ctrl, 200, 300)
        assertEquals(ModifierState.Latched, keys.stateOf(Modifier.Ctrl))

        // First letter: press with the key, release after; latch persists.
        val first = keys.beginCombination()
        assertEquals(setOf(Modifier.Ctrl), first)
        keys.endCombination()
        assertEquals(ModifierState.Latched, keys.stateOf(Modifier.Ctrl))
        assertEquals(
            listOf("down ctrl", "up ctrl", "down ctrl", "up ctrl"),
            rec.events,
        )

        // Second letter repeats the combination while latched.
        keys.beginCombination()
        keys.endCombination()
        assertEquals(
            listOf("down ctrl", "up ctrl", "down ctrl", "up ctrl", "down ctrl", "up ctrl"),
            rec.events,
        )
        assertEquals(ModifierState.Latched, keys.stateOf(Modifier.Ctrl))
    }

    @Test
    fun `armed and latched modifiers combine together, only one-shots are consumed`() {
        tap(Modifier.Ctrl, 0, 100)
        tap(Modifier.Ctrl, 200, 300) // Ctrl latched
        tap(Modifier.Alt, 400, 500) // Alt armed

        val plan = keys.beginCombination()
        assertEquals(setOf(Modifier.Ctrl, Modifier.Alt), plan)
        keys.endCombination()
        // Latched persists, armed is consumed.
        assertEquals(ModifierState.Latched, keys.stateOf(Modifier.Ctrl))
        assertEquals(ModifierState.None, keys.stateOf(Modifier.Alt))
        assertEquals(
            listOf(
                "down ctrl", "up ctrl", // arming tap
                "down alt", "up alt", // arming tap
                "down alt", "down ctrl", // combination press
                "up alt", "up ctrl", // combination release
            ),
            rec.events,
        )
    }

    // --- Leaving the Keyboard / Session end -----------------------------------

    @Test
    fun `leaving the keyboard clears arming but preserves latches`() {
        tap(Modifier.Ctrl, 0, 100) // armed
        tap(Modifier.Shift, 200, 300)
        tap(Modifier.Shift, 400, 500) // latched
        keys.onLeaveKeyboard()
        assertEquals(ModifierState.None, keys.stateOf(Modifier.Ctrl))
        assertEquals(ModifierState.Latched, keys.stateOf(Modifier.Shift))
        assertEquals(setOf(Modifier.Shift), keys.active)
        // A preserved latch is inert: leaving sent nothing more.
        assertEquals(
            listOf("down ctrl", "up ctrl", "down shift", "up shift"),
            rec.events,
        )
    }

    @Test
    fun `releaseAll clears everything and releases only presses actually sent`() {
        // Latch Ctrl (never sent), arm Alt (never sent), hold Win (sent).
        tap(Modifier.Ctrl, 0, 50)
        tap(Modifier.Ctrl, 100, 150)
        tap(Modifier.Alt, 200, 250)
        now = 300
        keys.onDown(Modifier.Win)
        assertEquals(setOf(Modifier.Ctrl, Modifier.Alt, Modifier.Win), keys.active)

        keys.releaseAll()
        assertEquals(emptySet<Modifier>(), keys.active)
        // The arming taps pressed physically; releaseAll upreleases only
        // the finger-held Win still down.
        assertEquals(
            listOf("down ctrl", "up ctrl", "down alt", "up alt", "down win", "up win"),
            rec.events,
        )
        // Idempotent: a second releaseAll sends nothing.
        keys.releaseAll()
        assertEquals(6, rec.events.size)
        assertTrue(keys.stateOf(Modifier.Ctrl) == ModifierState.None)
    }

    @Test
    fun `beginCombination with nothing active sends nothing`() {
        val plan = keys.beginCombination()
        assertEquals(emptySet<Modifier>(), plan)
        keys.endCombination()
        assertEquals(emptyList<String>(), rec.events)
    }
}
