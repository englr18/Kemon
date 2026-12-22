package id.kemon.input

import org.junit.Assert.assertEquals
import org.junit.Test

class TouchpadGesturesTest {
    private data class Event(val kind: String, val dx: Float = 0f, val dy: Float = 0f)

    private val moves = mutableListOf<Pair<Float, Float>>()
    private val scrolls = mutableListOf<Float>()
    private val clicks = mutableListOf<String>()
    private var now = 0L

    private val gestures = TouchpadGestures(
        slop = 8f,
        tapTimeoutMs = 250L,
        onMove = { dx, dy -> moves += dx to dy },
        onTapLeft = { clicks += "left" },
        onTapRight = { clicks += "right" },
        onScroll = { dY -> scrolls += dY },
        clock = { now },
    )

    private fun down(id: Int, x: Float = 0f, y: Float = 0f) = gestures.onDown(id, x, y)
    private fun move(id: Int, x: Float, y: Float) = gestures.onMove(id, x, y)
    private fun up(id: Int, x: Float, y: Float) = gestures.onUp(id, x, y)

    @Test
    fun `one finger moves emit each delta`() {
        down(1, 100f, 100f)
        move(1, 112f, 104f)
        move(1, 120f, 110f)
        up(1, 120f, 110f)

        assertEquals(listOf(12f to 4f, 8f to 6f), moves)
        assertEquals(emptyList<String>(), clicks)
        assertEquals(emptyList<Float>(), scrolls)
    }

    @Test
    fun `a quick single-finger tap clicks left`() {
        down(1, 100f, 100f)
        up(1, 102f, 103f) // within the slop, within the timeout

        assertEquals(listOf("left"), clicks)
        assertEquals(emptyList<Float>(), scrolls)
    }

    @Test
    fun `a slow press does not click`() {
        down(1, 100f, 100f)
        now = 600L
        up(1, 100f, 100f)

        assertEquals(emptyList<String>(), clicks)
    }

    @Test
    fun `a drag beyond the slop does not click on release`() {
        down(1, 100f, 100f)
        move(1, 130f, 100f) // beyond the 8px slop
        up(1, 130f, 100f)

        assertEquals(listOf(30f to 0f), moves)
        assertEquals(emptyList<String>(), clicks)
    }

    @Test
    fun `a quick two-finger tap clicks right`() {
        down(1, 100f, 100f)
        down(2, 140f, 100f)
        now = 100L
        up(1, 101f, 101f)
        up(2, 141f, 101f)

        assertEquals(listOf("right"), clicks)
        assertEquals(emptyList<Pair<Float, Float>>(), moves)
        assertEquals(emptyList<Float>(), scrolls)
    }

    @Test
    fun `a slow two-finger press does not click`() {
        down(1, 100f, 100f)
        down(2, 140f, 100f)
        now = 600L
        up(1, 100f, 100f)
        up(2, 140f, 100f)

        assertEquals(emptyList<String>(), clicks)
    }

    @Test
    fun `a two-finger drag scrolls vertically after the slop`() {
        down(1, 100f, 100f)
        down(2, 140f, 110f)

        // Within the slop: nothing yet.
        move(1, 101f, 104f)
        assertEquals(emptyList<Float>(), scrolls)

        // Cross the slop: the slop itself is swallowed (no jump).
        move(2, 141f, 124f)
        assertEquals(emptyList<Float>(), scrolls)

        // Then every centroid delta scrolls.
        move(2, 141f, 130f)
        move(2, 141f, 136f)
        assertEquals(listOf(3f, 3f), scrolls)
        assertEquals(emptyList<String>(), clicks)

        // Lifting both fingers after scrolling does not click.
        now = 2_000L
        up(1, 101f, 104f)
        up(2, 141f, 136f)
        assertEquals(emptyList<String>(), clicks)
    }

    @Test
    fun `lift-and-relift within the two-finger timeout still clicks right`() {
        down(1, 100f, 100f)
        down(2, 140f, 100f)
        now = 120L
        up(1, 100f, 100f)
        up(2, 140f, 100f)

        assertEquals(listOf("right"), clicks)
    }

    @Test
    fun `a drag before the second finger lands cancels the right tap`() {
        down(1, 100f, 100f)
        move(1, 140f, 100f) // drag well beyond the slop
        down(2, 160f, 100f)
        now = 100L
        up(1, 140f, 100f)
        up(2, 160f, 100f)

        assertEquals(emptyList<String>(), clicks)
    }

    @Test
    fun `three or more fingers are ignored until they are all up`() {
        down(1, 100f, 100f)
        down(2, 140f, 100f)
        down(3, 120f, 130f)
        move(2, 141f, 160f)
        up(1, 100f, 100f)
        up(2, 141f, 160f)
        up(3, 120f, 130f)

        assertEquals(emptyList<Float>(), scrolls)
        assertEquals(emptyList<String>(), clicks)
        assertEquals(emptyList<Pair<Float, Float>>(), moves)
    }

    @Test
    fun `a second gesture after reset starts clean`() {
        down(1, 100f, 100f)
        up(1, 100f, 100f)
        assertEquals(listOf("left"), clicks)

        gestures.reset()
        down(1, 100f, 100f)
        up(1, 100f, 100f)
        assertEquals(listOf("left", "left"), clicks)
    }
}