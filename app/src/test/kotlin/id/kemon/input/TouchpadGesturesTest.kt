package id.kemon.input

import org.junit.Assert.assertEquals
import org.junit.Test

class TouchpadGesturesTest {
    private val moves = mutableListOf<Pair<Float, Float>>()
    private val scrolls = mutableListOf<Float>()
    private val clicks = mutableListOf<String>()
    private val drags = mutableListOf<String>()
    private var now = 0L

    private val gestures = TouchpadGestures(
        tapSlopPx = 8f,
        oneFingerTapTimeoutMs = 250L,
        twoFingerTapTimeoutMs = 350L,
        scrollActivationSlopPx = 12f,
        dragHoldTimeoutMs = 500L,
        onMove = { dx, dy -> moves += dx to dy },
        onTapLeft = { clicks += "left" },
        onTapRight = { clicks += "right" },
        onScroll = { dY -> scrolls += dY },
        onDragStart = { drags += "start" },
        onDragEnd = { drags += "end" },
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
        now = 100L
        up(1, 130f, 100f)

        assertEquals(listOf(30f to 0f), moves)
        assertEquals(emptyList<String>(), clicks)
    }

    @Test
    fun `an asynchronous two-finger landing still clicks right`() {
        // The second finger lands 40 ms after the first, and the first
        // finger jitters a little while waiting.
        down(1, 100f, 100f)
        now = 10L
        move(1, 103f, 101f)
        now = 40L
        down(2, 140f, 112f)
        now = 60L
        move(1, 104f, 101f)
        now = 90L
        move(2, 141f, 113f)
        now = 110L
        up(1, 104f, 101f)
        now = 150L
        up(2, 141f, 113f)

        assertEquals(listOf("right"), clicks)
        assertEquals(emptyList<Float>(), scrolls)
        // Only the pre-landing jitter of the first finger was a cursor
        // move; the two-finger moves themselves emit nothing.
        assertEquals(listOf(3f to 1f), moves)
    }

    @Test
    fun `an asynchronous lift still clicks right and never turns into a scroll`() {
        down(1, 100f, 100f)
        down(2, 140f, 110f)

        // The first finger lifts while the second lingers: the remaining
        // finger's centroid is no longer the two-finger one, so it must not
        // be able to activate a scroll and eat the tap.
        now = 120L
        up(1, 100f, 100f)
        now = 150L
        move(2, 141f, 111f) // a small lift jitter
        now = 220L
        up(2, 141f, 111f)

        assertEquals(listOf("right"), clicks)
        assertEquals(emptyList<Float>(), scrolls)
    }

    @Test
    fun `vertically staggered fingers still click right`() {
        // Landing with fingers 45px apart vertically: the centroid anchor is
        // taken at the landing, so the stagger itself must not count.
        down(1, 100f, 100f)
        down(2, 150f, 145f)
        move(1, 101f, 104f)
        move(2, 151f, 149f)
        now = 120L
        up(1, 101f, 104f)
        now = 200L
        up(2, 151f, 149f)

        assertEquals(listOf("right"), clicks)
        assertEquals(emptyList<Float>(), scrolls)
    }

    @Test
    fun `slight first-finger travel before the second lands keeps the tap`() {
        // Pre-landing travel is forgiven the moment the second finger lands:
        // it is the landing that starts the two-finger candidate.
        down(1, 100f, 100f)
        now = 10L
        move(1, 115f, 102f) // 15px, beyond the one-finger tap slop
        now = 40L
        down(2, 140f, 110f)
        now = 120L
        up(1, 115f, 102f)
        now = 160L
        up(2, 140f, 110f)

        assertEquals(listOf("right"), clicks)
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
    fun `an asynchronous two-finger lift past the window does not click`() {
        down(1, 100f, 100f)
        now = 100L
        down(2, 140f, 100f)
        now = 200L
        up(1, 100f, 100f)
        now = 600L // 500 ms after the second landing: past the right-tap window
        up(2, 140f, 100f)

        assertEquals(emptyList<String>(), clicks)
    }

    @Test
    fun `a deliberate two-finger drag scrolls after the activation slop and never clicks`() {
        down(1, 100f, 100f)
        down(2, 140f, 110f)

        // Within the activation slop: nothing yet.
        move(1, 101f, 104f)
        move(2, 141f, 130f) // centroid has travelled 12: still candidate
        assertEquals(emptyList<Float>(), scrolls)

        // Cross the activation slop: swallowed (no jump), then every
        // centroid delta scrolls.
        move(2, 141f, 132f)
        assertEquals(emptyList<Float>(), scrolls)
        move(2, 141f, 138f)
        move(2, 141f, 144f)
        assertEquals(listOf(3f, 3f), scrolls)

        // Lifting after scrolling must not also right-click.
        now = 2_000L
        up(1, 101f, 104f)
        up(2, 141f, 144f)
        assertEquals(emptyList<String>(), clicks)
        assertEquals(emptyList<Pair<Float, Float>>(), moves)
    }

    @Test
    fun `a deliberate drag by the remaining finger withdraws the frozen tap`() {
        down(1, 100f, 100f)
        down(2, 140f, 110f)
        // First lift freezes the candidate; the remaining finger then
        // drags well beyond the tap slop: not a tap anymore.
        now = 60L
        up(1, 100f, 100f)
        now = 100L
        move(2, 170f, 110f)
        now = 200L
        up(2, 170f, 110f)

        assertEquals(emptyList<String>(), clicks)
        assertEquals(emptyList<Float>(), scrolls)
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
    fun `tap-hold then drag presses the left button for the drag and releases on lift`() {
        down(1, 100f, 100f)
        now = 100L
        move(1, 102f, 101f) // small jitter while holding: still a tap-hold candidate
        assertEquals(emptyList<String>(), drags)

        now = 600L // past the 500ms hold threshold
        move(1, 130f, 110f)
        assertEquals(listOf("start"), drags)

        // Further moves keep dragging (still emitting cursor deltas) and
        // must not re-press.
        move(1, 150f, 120f)
        assertEquals(listOf("start"), drags)

        up(1, 150f, 120f)
        assertEquals(listOf("start", "end"), drags)
        assertEquals(listOf(2f to 1f, 28f to 9f, 20f to 10f), moves)
        // A drag is not a tap: no click on release.
        assertEquals(emptyList<String>(), clicks)
    }

    @Test
    fun `movement beyond the slop before the hold threshold never starts a drag`() {
        down(1, 100f, 100f)
        move(1, 130f, 100f) // beyond the slop almost immediately: plain cursor move
        now = 600L
        move(1, 160f, 100f)
        up(1, 160f, 100f)

        assertEquals(emptyList<String>(), drags)
        assertEquals(emptyList<String>(), clicks)
        assertEquals(listOf(30f to 0f, 30f to 0f), moves)
    }

    @Test
    fun `holding still past the threshold and lifting without moving neither drags nor clicks`() {
        down(1, 100f, 100f)
        now = 600L
        up(1, 100f, 100f)

        assertEquals(emptyList<String>(), drags)
        assertEquals(emptyList<String>(), clicks)
    }

    @Test
    fun `resetting mid-drag releases the held button exactly once`() {
        down(1, 100f, 100f)
        now = 600L
        move(1, 120f, 100f)
        assertEquals(listOf("start"), drags)

        gestures.reset()
        gestures.reset()

        assertEquals(listOf("start", "end"), drags)
    }

    @Test
    fun `a second finger landing during a tap-hold drag does not scroll or end the drag`() {
        down(1, 100f, 100f)
        now = 600L
        move(1, 120f, 100f)
        assertEquals(listOf("start"), drags)

        down(2, 200f, 200f)
        move(2, 200f, 260f)
        move(1, 140f, 100f)
        assertEquals(emptyList<Float>(), scrolls)
        assertEquals(listOf("start"), drags)

        up(2, 200f, 260f)
        assertEquals(listOf("start"), drags)
        up(1, 140f, 100f)

        assertEquals(listOf("start", "end"), drags)
        assertEquals(listOf(20f to 0f, 20f to 0f), moves)
        assertEquals(emptyList<String>(), clicks)
    }

    @Test
    fun `a second finger landing before the hold threshold cancels the tap-hold`() {
        down(1, 100f, 100f)
        now = 100L
        down(2, 140f, 110f)
        now = 600L
        move(1, 101f, 130f)
        move(2, 141f, 140f) // centroid travels far past the scroll slop
        up(1, 101f, 130f)
        up(2, 141f, 140f)

        assertEquals(emptyList<String>(), drags)
        assertEquals(emptyList<String>(), clicks)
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