package id.kemon.input

/**
 * Issue #22 (UX-SPEC A7, review fix 4): the edge scroll strip. A one-finger
 * drag on the strip emits its vertical deltas on the same raw path the
 * two-finger scroll uses (`InputTransport.scroll`), so the Settings invert
 * toggle applies to the strip exactly as to two-finger scroll. Pure — fed by
 * raw pointer events from Compose, like [TouchpadGestures]. Positions are in
 * pixels; horizontal travel never scrolls.
 *
 * Only the first finger drives the strip: extra fingers landing mid-drag are
 * tracked inertly (their moves emit nothing) and never end the drag.
 */
class ScrollStripGestures(
    private val onScroll: (dY: Float) -> Unit,
) {
    private var pointerId = -1
    private var lastY = 0f

    fun onDown(id: Int, x: Float, y: Float) {
        if (pointerId != -1) return
        pointerId = id
        lastY = y
    }

    fun onMove(id: Int, x: Float, y: Float) {
        if (id != pointerId) return
        val dY = y - lastY
        lastY = y
        if (dY != 0f) onScroll(dY)
    }

    fun onUp(id: Int) {
        if (id == pointerId) pointerId = -1
    }

    /** Drops an in-flight strip drag (disposal, transport swap, cancel). */
    fun reset() {
        pointerId = -1
    }
}
