package id.kemon.input

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * FR-05/FR-06 touchpad gesture recognition: one-finger movement, tap for
 * left click, two-finger tap for right click, two-finger scroll, and
 * tap-hold click-and-drag. Pure — fed
 * by raw pointer events from Compose, so the rules are unit-testable with a
 * fake clock. All positions are in pixels.
 *
 * One finger:
 * - down → move mode; every move emits its delta immediately.
 * - Travel beyond [tapSlopPx] from the landing point, or lifting later than
 *   [oneFingerTapTimeoutMs], disqualifies the left-tap candidate.
 * - FR-06 tap-hold drag: holding within [tapSlopPx] of the landing point
 *   for [dragHoldTimeoutMs], then moving, queues the left press
 *   ([onDragStart]) before that move's delta enters the movement batcher;
 *   further moves keep dragging and lifting ends it ([onDragEnd]) instead
 *   of clicking. The press (control channel) and the deltas (UDP) travel
 *   separately, so which arrives first at the PC is not guaranteed — at
 *   most the first batched delta can outrun the press by a tick. Travel beyond
 *   the slop *before* the hold threshold is a plain cursor move and can
 *   never start a drag, so FR-05 movement is unchanged until activation.
 *   A second finger landing during the drag is inert. [reset] also ends
 *   an active drag, so a cancelled gesture never leaves the button held.
 *
 * Two fingers:
 * - The second landing enters the two-finger candidate; a right tap is then
 *   judged only by what happens while two fingers are down. The first
 *   finger's travel *before* the second lands never counts against it
 *   (landing is naturally asynchronous).
 * - Centroid travel beyond [scrollActivationSlopPx] activates scrolling
 *   (the activation slop is swallowed, so the mode switch never jumps);
 *   every later centroid move emits its vertical delta. A deliberate drag
 *   therefore scrolls and never right-clicks.
 * - The fingers lift asynchronously too: the first lift **freezes** the tap
 *   candidate. The remaining finger cannot activate a scroll (a lone
 *   finger does not scroll), and only deliberate travel beyond [tapSlopPx]
 *   during the lift withdraws the tap. Both lifting within
 *   [twoFingerTapTimeoutMs] of the second landing right-clicks — that window
 *   is its own, larger than the one-finger one, because landing and lifting
 *   two fingers is naturally less synchronised than tapping with one.
 * - Three or more fingers are ignored until they are all up.
 */
class TouchpadGestures(
    /** How far a finger may travel while a gesture still counts as a tap. */
    private val tapSlopPx: Float,
    /** Left-tap window: from one finger landing to it lifting. */
    private val oneFingerTapTimeoutMs: Long,
    /**
     * Right-tap window: from the *second* finger landing to the *last*
     * lifting. Deliberately larger than [oneFingerTapTimeoutMs]: landing
     * and lifting two fingers is naturally less synchronised.
     */
    private val twoFingerTapTimeoutMs: Long,
    /**
     * How far the two-finger centroid must travel before scrolling
     * activates. Deliberately separate from [tapSlopPx]: the whole
     * tap-vs-scroll decision for two fingers rides on this one value, so
     * it must be tuned on its own evidence (a small stagger or landing
     * jitter must not eat a tap, a deliberate drag must still scroll —
     * the swallowed slop flows as deltas once active, so a slightly larger
     * activation threshold costs no scroll responsiveness).
     */
    private val scrollActivationSlopPx: Float,
    /**
     * FR-06 tap-hold threshold: after holding one finger within
     * [tapSlopPx] of where it landed for this long, the next move presses
     * the left button and the gesture becomes a drag.
     */
    private val dragHoldTimeoutMs: Long,
    private val onMove: (dx: Float, dy: Float) -> Unit,
    private val onTapLeft: () -> Unit,
    private val onTapRight: () -> Unit,
    private val onScroll: (dY: Float) -> Unit,
    /** FR-06: the tap-hold drag's left button went down. */
    private val onDragStart: () -> Unit,
    /** FR-06: the tap-hold drag's left button went up (lift, or [reset]). */
    private val onDragEnd: () -> Unit,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private enum class Mode {
        NONE,
        /** One finger down: cursor moves, left-tap candidate. */
        ONE_FINGER,
        /** Two fingers down: right-tap candidate until the centroid activates scroll. */
        TWO_FINGER,
        /**
         * One of the two lifted without scroll activating: the right-tap
         * candidate is frozen and waits for the last finger to lift.
         */
        TWO_FINGER_LIFTING,
        /** Scroll happened, or three-plus fingers: inert until all fingers are up. */
        IGNORE,
    }

    private class Pointer(var x: Float, var y: Float)

    private val pointers = LinkedHashMap<Int, Pointer>()
    private var mode = Mode.NONE
    private var downAtMs = 0L

    // ONE_FINGER
    private var tapStartX = 0f
    private var tapStartY = 0f
    private var oneFingerBeyondTapSlop = false

    // FR-06 tap-hold drag (inside ONE_FINGER)
    private var dragActive = false
    private var dragPointerId = -1

    // TWO_FINGER / TWO_FINGER_LIFTING
    private var scrollActive = false
    private var scrollAnchorY = 0f
    private var pendingStartX = 0f
    private var pendingStartY = 0f
    private var pendingBeyondTapSlop = false

    fun onDown(id: Int, x: Float, y: Float) {
        if (pointers.containsKey(id)) return
        pointers[id] = Pointer(x, y)
        // FR-06: a finger landing mid-drag is inert — it neither starts a
        // two-finger gesture nor ends the drag; the drag finger keeps moving.
        if (dragActive) return
        downAtMs = clock()
        when (pointers.size) {
            1 -> {
                mode = Mode.ONE_FINGER
                tapStartX = x
                tapStartY = y
                oneFingerBeyondTapSlop = false
            }
            2 -> {
                // A fresh two-finger candidate: whatever the first finger did
                // before the second landed never counts against the tap —
                // landing two fingers is naturally asynchronous.
                mode = Mode.TWO_FINGER
                oneFingerBeyondTapSlop = false
                pendingBeyondTapSlop = false
                scrollActive = false
                scrollAnchorY = centroidY()
            }
            else -> mode = Mode.IGNORE
        }
    }

    fun onMove(id: Int, x: Float, y: Float) {
        val pointer = pointers[id] ?: return
        when (mode) {
            Mode.ONE_FINGER -> {
                val dx = x - pointer.x
                val dy = y - pointer.y
                pointer.x = x
                pointer.y = y
                if (dragActive) {
                    // Only the drag finger moves the cursor; fingers that
                    // landed mid-drag just track position inertly.
                    if (id == dragPointerId && (dx != 0f || dy != 0f)) onMove(dx, dy)
                    return
                }
                // FR-06: held within the slop past the hold threshold, this
                // move starts the drag — queue the press, then carry the
                // delta into the batcher. Cross-channel arrival order is
                // still not guaranteed (see the class doc). Slop travel
                // from *earlier* moves disqualifies: a deliberate cursor
                // move never becomes a mid-path drag.
                if (!oneFingerBeyondTapSlop && clock() - downAtMs >= dragHoldTimeoutMs) {
                    dragActive = true
                    dragPointerId = id
                    onDragStart()
                }
                if (dx != 0f || dy != 0f) onMove(dx, dy)
                if (!oneFingerBeyondTapSlop &&
                    distance(tapStartX, tapStartY, x, y) > tapSlopPx
                ) {
                    oneFingerBeyondTapSlop = true
                }
            }
            Mode.TWO_FINGER -> {
                pointer.x = x
                pointer.y = y
                if (!scrollActive) {
                    if (abs(centroidY() - scrollAnchorY) <= scrollActivationSlopPx) return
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
            Mode.TWO_FINGER_LIFTING -> {
                pointer.x = x
                pointer.y = y
                // A jitter while the last finger lifts keeps the tap
                // candidate; a deliberate drag withdraws it.
                if (!pendingBeyondTapSlop &&
                    distance(pendingStartX, pendingStartY, x, y) > tapSlopPx
                ) {
                    pendingBeyondTapSlop = true
                }
            }
            Mode.NONE, Mode.IGNORE -> {}
        }
    }

    fun onUp(id: Int, x: Float, y: Float) {
        if (pointers.remove(id) == null) return
        if (dragActive) {
            // FR-06: lifting a bystander finger never ends the drag; lifting
            // the drag finger releases the button (never a tap click).
            // Other fingers still down stay inert until they all lift.
            if (id == dragPointerId) {
                endDrag()
                if (pointers.isEmpty()) reset() else mode = Mode.IGNORE
            }
            return
        }
        if (pointers.isEmpty()) {
            val elapsed = clock() - downAtMs
            when (mode) {
                Mode.ONE_FINGER ->
                    if (!oneFingerBeyondTapSlop && elapsed <= oneFingerTapTimeoutMs) {
                        onTapLeft()
                    }
                Mode.TWO_FINGER ->
                    if (!scrollActive && elapsed <= twoFingerTapTimeoutMs) {
                        onTapRight()
                    }
                Mode.TWO_FINGER_LIFTING ->
                    if (!pendingBeyondTapSlop && elapsed <= twoFingerTapTimeoutMs) {
                        onTapRight()
                    }
                Mode.NONE, Mode.IGNORE -> {}
            }
            reset()
        } else if (mode == Mode.TWO_FINGER) {
            if (scrollActive) {
                // Mid-scroll lift: scrolling is over, the remaining finger
                // stays inert until it lifts too.
                mode = Mode.IGNORE
            } else {
                // The first of two lifted without scroll activating: freeze
                // the tap candidate. A lone remaining finger can no longer
                // activate a scroll (its centroid is not the two-finger
                // one the anchor was set from) and must not silently
                // disqualify the tap.
                mode = Mode.TWO_FINGER_LIFTING
                val remaining = pointers.values.first()
                pendingStartX = remaining.x
                pendingStartY = remaining.y
                pendingBeyondTapSlop = false
            }
        }
    }

    /**
     * Clear every pointer and candidate; called when a gesture ends
     * abnormally. An active FR-06 drag is released first, so a cancelled
     * or disposed gesture never leaves the left button held on the PC
     * (the agent also releases it when the Session ends, SPEC section 8).
     */
    fun reset() {
        endDrag()
        pointers.clear()
        mode = Mode.NONE
        oneFingerBeyondTapSlop = false
        pendingBeyondTapSlop = false
        scrollActive = false
    }

    private fun endDrag() {
        if (!dragActive) return
        dragActive = false
        dragPointerId = -1
        onDragEnd()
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