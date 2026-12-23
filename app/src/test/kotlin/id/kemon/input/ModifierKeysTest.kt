package id.kemon.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * UX-SPEC section 3 (Q7/Q35/Q36/Q37, review fix 6, issue #20): the modifier
 * state model — finger-held momentary, one-shot armed, latched. Arming,
 * latching and unlatching send NO modifier press by themselves; the press
 * goes out only together with the key the modifier modifies. Timings are
 * pinned literally (thresholds under test, per §3: 300 ms double-tap
 * window from the first tap lift).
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

    /** A deliberate hold: down at [downAt], lift at [upAt] (past the 300 ms tap bound). */
    private fun hold(modifier: Modifier, downAt: Long, upAt: Long) {
        now = downAt
        keys.onDown(modifier)
        now = upAt
        keys.onUp(modifier)
    }

    // --- Finger-held (momentary) -------------------------------------------

    @Test
    fun `a deliberate hold is a real press pair on lift`() {
        now = 0
        keys.onDown(Modifier.Win)
        assertEquals(ModifierState.Pressed, keys.stateOf(Modifier.Win))
        assertEquals(setOf(Modifier.Win), keys.active)
        // Nothing sent while held: the press goes out with a committing key,
        // or as the lone pair at lift (a held Win alone may open Start).
        assertEquals(emptyList<String>(), rec.events)

        now = 1_000
        keys.onUp(Modifier.Win)
        assertEquals(ModifierState.None, keys.stateOf(Modifier.Win))
        assertEquals(emptySet<Modifier>(), keys.active)
        assertEquals(listOf("down win", "up win"), rec.events)
    }

    @Test
    fun `a second finger on a pressed modifier changes nothing`() {
        now = 0
        keys.onDown(Modifier.Win)
        // A repeat press for the same modifier is ignored.
        keys.onDown(Modifier.Win)
        assertEquals(setOf(Modifier.Win), keys.active)
        assertEquals(emptyList<String>(), rec.events)
        // ...and one lift still resolves it (301 ms: a deliberate hold).
        now = 301
        keys.onUp(Modifier.Win)
        assertEquals(listOf("down win", "up win"), rec.events)
    }

    // --- One-shot (armed) ----------------------------------------------------

    @Test
    fun `a single tap arms the modifier and sends nothing to the PC`() {
        tap(Modifier.Ctrl, 0, 100)
        assertEquals(ModifierState.Armed, keys.stateOf(Modifier.Ctrl))
        assertEquals(setOf(Modifier.Ctrl), keys.active)
        // Arming by itself sends no press (Q7) — AC1's Win check in miniature.
        assertEquals(emptyList<String>(), rec.events)
    }

    @Test
    fun `arming persists past the window until its key commits`() {
        tap(Modifier.Ctrl, 0, 100)
        // No auto-cancel at 300 ms: arming persists (Q7/Q37).
        assertEquals(ModifierState.Armed, keys.stateOf(Modifier.Ctrl))
        val plan = keys.beginCombination()
        assertEquals(setOf(Modifier.Ctrl), plan)
        keys.endCombination()
        assertEquals(ModifierState.None, keys.stateOf(Modifier.Ctrl))
        assertEquals(listOf("down ctrl", "up ctrl"), rec.events)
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
        // Only the combination pressed anything.
        assertEquals(
            listOf("down ctrl", "down shift", "up ctrl", "up shift"),
            rec.events,
        )
    }

    @Test
    fun `two taps more than 300ms apart after the first lift cancel instead of latching`() {
        // AC6: arm then cancel — the second tap down (401) is 301 ms after
        // the first lift (100): past the 300 ms window.
        tap(Modifier.Win, 0, 100)
        assertEquals(ModifierState.Armed, keys.stateOf(Modifier.Win))
        tap(Modifier.Win, 401, 500)
        assertEquals(ModifierState.None, keys.stateOf(Modifier.Win))
        assertEquals(emptySet<Modifier>(), keys.active)
        // Neither tap opened Start: no lone press was ever sent.
        assertEquals(emptyList<String>(), rec.events)
        // A following letter is plain (the cancelled arming does not fire).
        assertEquals(emptySet<Modifier>(), keys.beginCombination())
        keys.endCombination()
        assertEquals(emptyList<String>(), rec.events)
    }

    @Test
    fun `tapping an armed modifier within the window latches instead of cancelling`() {
        tap(Modifier.Ctrl, 0, 100)
        // Down at 400 == 100+300: the inclusive window boundary latches.
        tap(Modifier.Ctrl, 400, 500)
        assertEquals(ModifierState.Latched, keys.stateOf(Modifier.Ctrl))
        assertEquals(emptyList<String>(), rec.events)
    }

    @Test
    fun `a held second touch on an armed modifier cancels without a lone press`() {
        tap(Modifier.Ctrl, 0, 100)
        // Second touch inside the window but held long: not a double-tap.
        hold(Modifier.Ctrl, 200, 1_000)
        assertEquals(ModifierState.None, keys.stateOf(Modifier.Ctrl))
        assertEquals(emptySet<Modifier>(), keys.active)
        assertEquals(emptyList<String>(), rec.events)
    }

    // --- Latched ---------------------------------------------------------------

    @Test
    fun `a double tap latches without sending a press`() {
        // AC1: double-tap Win from unlatched → latched, Start does not open.
        tap(Modifier.Win, 0, 100)
        assertEquals(ModifierState.Armed, keys.stateOf(Modifier.Win))
        tap(Modifier.Win, 200, 300)
        assertEquals(ModifierState.Latched, keys.stateOf(Modifier.Win))
        assertEquals(setOf(Modifier.Win), keys.active)
        assertEquals(emptyList<String>(), rec.events)
    }

    @Test
    fun `a tap on a latched modifier unlatches without sending a press`() {
        // AC1: tap the latched Win once → unlatched, Start does not open.
        tap(Modifier.Win, 0, 100)
        tap(Modifier.Win, 200, 300)
        assertEquals(ModifierState.Latched, keys.stateOf(Modifier.Win))

        tap(Modifier.Win, 1_000, 1_100)
        assertEquals(ModifierState.None, keys.stateOf(Modifier.Win))
        assertEquals(emptySet<Modifier>(), keys.active)
        assertEquals(emptyList<String>(), rec.events)
    }

    @Test
    fun `a latched modifier persists across combinations`() {
        // AC-ish (latch Ctrl, type c twice → two Ctrl+C).
        tap(Modifier.Ctrl, 0, 100)
        tap(Modifier.Ctrl, 200, 300)
        assertEquals(ModifierState.Latched, keys.stateOf(Modifier.Ctrl))

        // First letter: press with the key, release after; latch persists.
        val first = keys.beginCombination()
        assertEquals(setOf(Modifier.Ctrl), first)
        keys.endCombination()
        assertEquals(ModifierState.Latched, keys.stateOf(Modifier.Ctrl))
        assertEquals(listOf("down ctrl", "up ctrl"), rec.events)

        // Second letter repeats the combination while latched.
        keys.beginCombination()
        keys.endCombination()
        assertEquals(
            listOf("down ctrl", "up ctrl", "down ctrl", "up ctrl"),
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
            listOf("down alt", "down ctrl", "up alt", "up ctrl"),
            rec.events,
        )
    }

    @Test
    fun `a finger-held modifier carries combinations and releases on lift`() {
        // Finger down; a letter commits mid-touch: the modifier presses
        // with the letter only, and stays down while the finger holds.
        now = 0
        keys.onDown(Modifier.Ctrl)
        now = 150
        val plan = keys.beginCombination()
        assertEquals(setOf(Modifier.Ctrl), plan)
        assertEquals(listOf("down ctrl"), rec.events)
        keys.endCombination()
        // Finger still down: the press stays (physical hold holds it).
        assertEquals(listOf("down ctrl"), rec.events)
        assertEquals(ModifierState.Pressed, keys.stateOf(Modifier.Ctrl))
        // Lift past the tap bound: releases, does not arm-and-leak.
        now = 1_000
        keys.onUp(Modifier.Ctrl)
        assertEquals(listOf("down ctrl", "up ctrl"), rec.events)
        assertEquals(ModifierState.None, keys.stateOf(Modifier.Ctrl))
    }

    @Test
    fun `a quick lift after a combination during the touch does not arm`() {
        now = 0
        keys.onDown(Modifier.Ctrl)
        now = 100
        keys.beginCombination()
        keys.endCombination()
        // The combination already spent the modifier; a quick lift must not
        // leave it armed for the next key.
        now = 150
        keys.onUp(Modifier.Ctrl)
        assertEquals(ModifierState.None, keys.stateOf(Modifier.Ctrl))
        assertEquals(listOf("down ctrl", "up ctrl"), rec.events)
    }

    // --- Leaving the Keyboard / Session end -----------------------------------

    @Test
    fun `leaving the keyboard clears arming but preserves latches`() {
        // Q37 (mode switch or Back): arming cleared, latch preserved inert.
        tap(Modifier.Ctrl, 0, 100) // armed
        tap(Modifier.Shift, 200, 300)
        tap(Modifier.Shift, 400, 500) // latched
        keys.onLeaveKeyboard()
        assertEquals(ModifierState.None, keys.stateOf(Modifier.Ctrl))
        assertEquals(ModifierState.Latched, keys.stateOf(Modifier.Shift))
        assertEquals(setOf(Modifier.Shift), keys.active)
        assertEquals(emptyList<String>(), rec.events)
        // The preserved latch works again on return.
        val plan = keys.beginCombination()
        assertEquals(setOf(Modifier.Shift), plan)
        keys.endCombination()
        assertEquals(listOf("down shift", "up shift"), rec.events)
        assertEquals(ModifierState.Latched, keys.stateOf(Modifier.Shift))
    }

    @Test
    fun `releaseAll sends nothing for armed or latched modifiers`() {
        // Latch Ctrl and arm Alt: neither ever pressed anything.
        tap(Modifier.Ctrl, 0, 50)
        tap(Modifier.Ctrl, 100, 150)
        tap(Modifier.Alt, 200, 250)
        assertEquals(setOf(Modifier.Ctrl, Modifier.Alt), keys.active)

        keys.releaseAll()
        assertEquals(emptySet<Modifier>(), keys.active)
        assertEquals(emptyList<String>(), rec.events)
        // Idempotent: a second releaseAll sends nothing.
        keys.releaseAll()
        assertEquals(emptyList<String>(), rec.events)
        assertTrue(keys.stateOf(Modifier.Ctrl) == ModifierState.None)
    }

    @Test
    fun `releaseAll releases a modifier pressed for a combination in flight`() {
        now = 0
        keys.onDown(Modifier.Ctrl)
        now = 150
        keys.beginCombination()
        assertEquals(listOf("down ctrl"), rec.events)
        // Session ends mid-combination: exactly one up, nothing held back.
        keys.releaseAll()
        assertEquals(listOf("down ctrl", "up ctrl"), rec.events)
        assertEquals(emptySet<Modifier>(), keys.active)
        // The in-flight touch's lift is a no-op now.
        now = 900
        keys.onUp(Modifier.Ctrl)
        assertEquals(listOf("down ctrl", "up ctrl"), rec.events)
    }

    @Test
    fun `beginCombination with nothing active sends nothing`() {
        val plan = keys.beginCombination()
        assertEquals(emptySet<Modifier>(), plan)
        keys.endCombination()
        assertEquals(emptyList<String>(), rec.events)
    }
}
