package id.kemon.input

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * FR-05 touchpad gesture recognition: one-finger movement, tap for left
 * click, two-finger tap for right click, and two-finger scroll. Pure — fed
 * by raw pointer events from Compose, so the rules are unit-testable with a
 * fake clock. All positions are in pixels.
 *
 * - One finger down → move mode; every move emits its delta immediately.
 *   A slop beyond [slop] px disqualifies the tap candidate.
 * - Two fingers down → scroll candidate. The first centroid movement beyond
 *   [slop] activates scrolling (swallowing the slop, so the mode switch never
 *   jumps); every later centroid move emits its vertical delta.
 * - All fingers up within [tapTimeoutMs] without slop → left tap (one
 *  finger) or right tap (two fingers).
 * - Three or more fingers are ignored until they are all up.
 */
class TouchpadGestures(
    private val slop: Float,
    private val tapTimeoutMs: Long,
    private val onMove: (dx: Float, dy: Float) -> Unit,
    private val onTapLeft: () -> Unit,
    private val onTapRight: () -> Unit,
    private val onScroll: (dY: Float) -> Unit,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private enum class Mode { NONE, MOVE, SCROLL, IGNORE }

    private class Pointer(var x: Float, var y: Float)

    private val pointers = LinkedHashMap<Int, Pointer>()
    private var mode = Mode.NONE
    private var downAtMs = 0L
    private var tapStartX = 0f
    private var tapStartY = 0f
    private var movedBeyondSlop = false
    private var scrollActive = false
    private var scrollAnchorY = 0f

    fun onDown(id: Int, x: Float, y: Float) {
        if (pointers.containsKey(id)) return
        pointers[id] = Pointer(x, y)
        downAtMs = clock()
        when (pointers.size) {
            1 -> {
                mode = Mode.MOVE
                tapStartX = x
                tapStartY = y
                movedBeyondSlop = false
            }
            2 -> {
                // Even mid-drag of the first finger: only the post-slop
                // centroid travel decides scroll vs. right tap, so the
                // first finger's own drag is not re-credited to the tap.
                mode = Mode.SCROLL
                scrollActive = false
                scrollAnchorY = centroidY()
            }
            else -> mode = Mode.IGNORE
        }
    }

    fun onMove(id: Int, x: Float, y: Float) {
        val pointer = pointers[id] ?: return
        when (mode) {
            Mode.MOVE -> {
                val dx = x - pointer.x
                val dy = y - pointer.y
                pointer.x = x
                pointer.y = y
                if (dx != 0f || dy != 0f) onMove(dx, dy)
                if (!movedBeyondSlop && distance(tapStartX, tapStartY, x, y) > slop) {
                    movedBeyondSlop = true
                }
            }
            Mode.SCROLL -> {
                pointer.x = x
                pointer.y = y
                if (!scrollActive) {
                    if (abs(centroidY() - scrollAnchorY) <= slop) return
                    // Activate at the crossing point and swallow the slop.
                    scrollActive = true
                    scrollAnchorY = centroidY()
                    return
                }
                val current = centroidY()
                val dY = current - scrollAnchorY
                scrollAnchorY = current
                if (dY != 0f) onScroll(dY)
            }
            Mode.NONE, Mode.IGNORE -> {}
        }
    }

    fun onUp(id: Int, x: Float, y: Float) {
        if (pointers.remove(id) == null) return
        if (pointers.isEmpty()) {
            val elapsed = clock() - downAtMs
            val single = mode == Mode.MOVE && !movedBeyondSlop
            val twoFinger = mode == Mode.SCROLL && !scrollActive && !movedBeyondSlop
            when {
                single && elapsed <= tapTimeoutMs -> onTapLeft()
                twoFinger && elapsed <= tapTimeoutMs -> onTapRight()
            }
            reset()
        } else if (mode == Mode.SCROLL && scrollActive) {
            // One of the two fingers lifted mid-scroll: scrolling is over,
            // the remaining finger stays inert until it lifts too.
            mode = Mode.IGNORE
        }
    }

    /** Clear every pointer and candidate; called when a gesture ends abnormally. */
    fun reset() {
        pointers.clear()
        mode = Mode.NONE
        movedBeyondSlop = false
        scrollActive = false
    }

    private fun centroidY(): Float {
        if (pointers.isEmpty()) return 0f
        var sum = 0f
        pointers.values.forEach { sum += it.y }
        return sum / pointers.size
    }

    private fun distance(x0: Float, y0: Float, x: Float, y: Float): Float {
        val dx = x - x0
        val dy = y - y0
        return sqrt(dx * dx + dy * dy)
    }
}