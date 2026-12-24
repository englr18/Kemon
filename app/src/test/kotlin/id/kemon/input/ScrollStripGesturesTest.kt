package id.kemon.input

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Issue #22 (UX-SPEC A7, review fix 4): one-finger drag on the touchpad's
 * edge scroll strip scrolls, through the same raw deltas the two-finger
 * scroll feeds to `transport.scroll()` — so the Settings invert toggle
 * applies to the strip exactly as to two-finger scroll.
 */
class ScrollStripGesturesTest {
    private val scrolls = mutableListOf<Float>()
    private val strip = ScrollStripGestures(onScroll = { dY -> scrolls += dY })

    @Test
    fun `one-finger vertical drag emits each vertical delta in order`() {
        strip.onDown(1, 10f, 100f)
        strip.onMove(1, 12f, 130f) // horizontal drift does not scroll
        strip.onMove(1, 12f, 110f) // dragging back up scrolls up
        strip.onMove(1, 12f, 160f)
        strip.onUp(1)

        assertEquals(listOf(30f, -20f, 50f), scrolls)
    }

    @Test
    fun `a second finger landing on the strip is inert`() {
        strip.onDown(1, 10f, 100f)
        strip.onDown(2, 20f, 100f)
        strip.onMove(2, 20f, 200f)
        strip.onMove(1, 10f, 140f)
        strip.onUp(2)
        strip.onMove(1, 10f, 170f)
        strip.onUp(1)

        assertEquals(listOf(40f, 30f), scrolls)
    }

    @Test
    fun `lifting ends the strip gesture and a fresh drag starts clean`() {
        strip.onDown(1, 10f, 100f)
        strip.onMove(1, 10f, 120f)
        strip.onUp(1)
        strip.onMove(1, 10f, 300f) // no finger down: ignored

        strip.onDown(1, 10f, 50f)
        strip.onMove(1, 10f, 40f)
        strip.onUp(1)

        assertEquals(listOf(20f, -10f), scrolls)
    }

    @Test
    fun `reset drops an in-flight strip drag without emitting`() {
        strip.onDown(1, 10f, 100f)
        strip.onMove(1, 10f, 130f)
        strip.reset()
        strip.onMove(1, 10f, 200f)

        assertEquals(listOf(30f), scrolls)
    }
}
