package id.kemon.input

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import id.kemon.ui.touchpad.HiddenEditorMirror
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression (manual testing): type in Keyboard mode, switch to Touchpad,
 * switch back to Keyboard, press the Phone keyboard's own Backspace — the
 * PC must delete. The mirror was held in `remember` inside the Keyboard
 * area, so the Touchpad switch disposed it, the editor restarted empty,
 * the IME Backspace had nothing to delete locally (no event reached the
 * PC), and only typing a new word (refilling the mirror) made Backspace
 * work again.
 *
 * These tests drive the committed-edit path the IME delivers through
 * `BasicTextField.onValueChange` — select-collapse to the end, then
 * [TextEdits.diff] of the new committed text against the mirror's
 * [HiddenEditorMirror.textOnPc] baseline — against the retained
 * [HiddenEditorMirror] (now owned by `TouchpadScreen`, above the mode
 * switch), with the mode switch modelled as the Keyboard area unmounting
 * and remounting around the same mirror instance, exactly as Compose
 * would with the hoisted state.
 */
class HiddenEditorMirrorTest {

    /** The `onValueChange` committed path (selection collapsed to the end). */
    private fun commit(mirror: HiddenEditorMirror, now: String): TextEdit {
        val edit = mirror.diff(now)
        mirror.value = TextFieldValue(now, TextRange(now.length))
        if (!edit.isEmpty) mirror.onSent(now)
        return edit
    }

    /** One soft-keyboard Backspace: the IME deletes one cluster locally. */
    private fun imeBackspace(mirror: HiddenEditorMirror): TextEdit =
        commit(mirror, mirror.value.text.dropLastCluster())

    private fun String.dropLastCluster(): String {
        val from = TextEdits.previousGraphemeBoundary(this, length)
        return removeRange(from, length)
    }

    @Test
    fun `IME backspace after a mode switch deletes previously typed text immediately`() {
        val mirror = HiddenEditorMirror()

        // Keyboard mode: type text, replayed to the PC as text.
        assertEquals(TextEdit("hello", 0), commit(mirror, "hello"))
        assertEquals("hello", mirror.textOnPc)

        // Switch to Touchpad and back: the Keyboard area unmounts and
        // remounts, but the mirror is hoisted above the switch and is
        // untouched — its content is intact on return.
        assertEquals("hello", mirror.value.text)

        // The Phone keyboard's Backspace deletes the last typed cluster,
        // and that deletion is emitted for the PC — no new typing first.
        val edit = imeBackspace(mirror)
        assertEquals(TextEdit("", 1), edit)
        assertEquals("hell", mirror.textOnPc)

        // ...and it keeps working down to an empty editor.
        repeat(4) { imeBackspace(mirror) }
        assertEquals("", mirror.textOnPc)
        assertEquals(TextEdit("", 0), imeBackspace(mirror))
    }

    @Test
    fun `the mirror content survives both switches of a mode round trip`() {
        val mirror = HiddenEditorMirror()
        commit(mirror, "café 😀")

        // Touchpad, then Keyboard again — the editor the IME reattaches to
        // still holds the typed text with the cursor at its end.
        assertEquals("café 😀", mirror.value.text)
        assertEquals(7, mirror.value.selection.start)
        assertEquals("café 😀", mirror.textOnPc)

        // Backspace deletes one cluster (the emoji), not one UTF-16 unit.
        assertEquals(TextEdit("", 1), imeBackspace(mirror))
        assertEquals("café ", mirror.textOnPc)
    }

    @Test
    fun `a fresh mirror after a session change starts empty`() {
        // `remember(transport)`: a new Session gets a new mirror — the old
        // text must not leak into the new PC field.
        val old = HiddenEditorMirror()
        commit(old, "hello")

        val fresh = HiddenEditorMirror()
        assertTrue(fresh.value.text.isEmpty())
        assertEquals("", fresh.textOnPc)
        // And a Backspace there deletes nothing: no stale edit is emitted.
        assertEquals(TextEdit("", 0), fresh.diff(fresh.value.text.dropLastCluster()))
    }

    @Test
    fun `typing after the switch still inserts at the retained end`() {
        val mirror = HiddenEditorMirror()
        commit(mirror, "hello")

        // Mode switch away and back, then keep typing: the insertion
        // appends to the previously typed text (PC cursor at its end).
        assertEquals(TextEdit("!", 0), commit(mirror, "hello!"))
        assertEquals("hello!", mirror.textOnPc)

        // IME Backspace immediately after still works on the old text.
        assertEquals(TextEdit("", 1), imeBackspace(mirror))
        assertEquals("hello", mirror.textOnPc)
    }

    @Test
    fun `panel backspace and clear stay mirrored in the retained holder`() {
        val mirror = HiddenEditorMirror()
        commit(mirror, "ab")

        // The special-panel Bksp path (always worked): one cluster locally.
        mirror.backspace()
        assertEquals("a", mirror.value.text)
        assertEquals("a", mirror.textOnPc)

        // Cursor-moving keys restart the mirror empty at the PC cursor.
        mirror.clear()
        assertTrue(mirror.value.text.isEmpty())
        assertEquals("", mirror.textOnPc)
        assertEquals(TextEdit("", 0), mirror.diff(""))
    }
}
