package id.kemon.input

import org.junit.Assert.assertEquals
import org.junit.Test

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

    @Test
    fun `touch press and lift release sends down then up`() {
        now = 0
        keys.onDown(Modifier.Ctrl)
        assertEquals(setOf(Modifier.Ctrl), keys.active)
        keys.onUp(Modifier.Ctrl)
        assertEquals(emptySet<Modifier>(), keys.active)
        assertEquals(listOf("down ctrl", "up ctrl"), rec.events)
    }

    @Test
    fun `a quick double tap latches and one more tap unlatches`() {
        // First quick tap: a plain press and release.
        now = 0
        keys.onDown(Modifier.Ctrl)
        now = 100
        keys.onUp(Modifier.Ctrl)

        // Second quick tap within the double-tap window: latches — the
        // release is NOT sent, the modifier stays down on the PC.
        now = 300
        keys.onDown(Modifier.Ctrl)
        now = 400
        keys.onUp(Modifier.Ctrl)
        assertEquals(setOf(Modifier.Ctrl), keys.active)
        assertEquals(listOf("down ctrl", "up ctrl", "down ctrl"), rec.events)

        // Tapping the latched modifier unlatches it (release on touch).
        now = 1_000
        keys.onDown(Modifier.Ctrl)
        assertEquals(emptySet<Modifier>(), keys.active)
        assertEquals(
            listOf("down ctrl", "up ctrl", "down ctrl", "up ctrl"),
            rec.events,
        )
        // Its lift is a no-op: nothing was pressed.
        keys.onUp(Modifier.Ctrl)
        assertEquals(
            listOf("down ctrl", "up ctrl", "down ctrl", "up ctrl"),
            rec.events,
        )
    }

    @Test
    fun `a held press longer than a tap never latches`() {
        now = 0
        keys.onDown(Modifier.Alt)
        // 301 ms: past the 300 ms quick-press window (pinned literally, not
        // via the impl constant, so the threshold itself is under test).
        now = 301
        keys.onUp(Modifier.Alt)
        assertEquals(emptySet<Modifier>(), keys.active)
        assertEquals(listOf("down alt", "up alt"), rec.events)
    }

    @Test
    fun `a second tap after the double tap window is a plain press`() {
        now = 0
        keys.onDown(Modifier.Shift)
        now = 100
        keys.onUp(Modifier.Shift)
        // The next tap starts later than the window from the last lift
        // (501 ms past a 100 ms lift: past the 500 ms double-tap window).
        now = 601
        keys.onDown(Modifier.Shift)
        now = 500
        keys.onUp(Modifier.Shift)
        assertEquals(emptySet<Modifier>(), keys.active)
        assertEquals(
            listOf("down shift", "up shift", "down shift", "up shift"),
            rec.events,
        )
    }

    @Test
    fun `releaseAll releases the latched and the finger held`() {
        // Latch Ctrl, hold Win with a finger.
        now = 0
        keys.onDown(Modifier.Ctrl)
        now = 50
        keys.onUp(Modifier.Ctrl)
        now = 100
        keys.onDown(Modifier.Ctrl)
        now = 150
        keys.onUp(Modifier.Ctrl)
        keys.onDown(Modifier.Win)
        assertEquals(setOf(Modifier.Ctrl, Modifier.Win), keys.active)

        // Disposal / transport change: everything off, exactly once each.
        keys.releaseAll()
        assertEquals(emptySet<Modifier>(), keys.active)
        assertEquals(
            listOf("down ctrl", "up ctrl", "down ctrl", "down win", "up win", "up ctrl"),
            rec.events,
        )
        // Idempotent: a second releaseAll sends nothing.
        keys.releaseAll()
        assertEquals(6, rec.events.size)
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
        keys.onUp(Modifier.Win)
        assertEquals(listOf("down win", "up win"), rec.events)
    }
}
