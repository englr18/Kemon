package id.kemon.ui.touchpad

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import id.kemon.input.TextEdit
import id.kemon.input.TextEdits

/**
 * The hidden IME editor's text mirror (FR-07, UX-SPEC A8/Q6): [value] is the
 * editor content the IME edits, and [textOnPc] is the baseline
 * [TextEdits.diff] compares committed edits against — the text the PC
 * currently shows from this field, with the PC cursor at its end.
 *
 * Lifetime: this holder is `remember`ed in `TouchpadScreen` (above the
 * Keyboard/Touchpad mode switch), keyed on the transport, so the mirror
 * survives a round trip through Touchpad mode for the life of the session
 * screen. Held inside the Keyboard area instead, a mode switch disposed it
 * and the mirror restarted empty — with an empty editor the Phone keyboard's
 * own Backspace key has nothing to delete locally, emits no key event, and
 * the PC never sees the deletion until new text refills the mirror.
 *
 * The mirror is transient UI state only: reset whenever the Session
 * (transport) changes, never persisted, never logged (SPEC section 12).
 * Its content is never rendered (see [HiddenEditorVisualTransformation]).
 */
internal class HiddenEditorMirror {

    /** The editor content the IME edits: committed text plus any composing region. */
    var value by mutableStateOf(TextFieldValue(""))

    /** What the PC currently shows from this field: the diff baseline. */
    var textOnPc by mutableStateOf("")

    /**
     * Drops the mirror back to empty: the editor is fresh again, anchored at
     * wherever the PC cursor sits now (Enter/cursor-moving keys, IME Enter).
     */
    fun clear() {
        value = TextFieldValue("")
        textOnPc = ""
    }

    /**
     * Records a committed edit as sent on the PC: [textOnPc] becomes the new
     * editor text, then [TextEdits.trimMirror] bounds both sides by dropping
     * the already-sent oldest prefix. Call only for edits actually sent.
     */
    fun onSent(newText: String) {
        textOnPc = newText
        val (trimmed, dropped) = TextEdits.trimMirror(textOnPc)
        if (dropped > 0) {
            textOnPc = trimmed
            value = value.copy(
                text = trimmed,
                selection = TextRange(
                    (value.selection.start - dropped).coerceIn(0, trimmed.length),
                    (value.selection.end - dropped).coerceIn(0, trimmed.length),
                ),
            )
        }
    }

    /**
     * The FR-08 panel Backspace's local half: mirrors the PC's deletion (one
     * grapheme cluster before the mirror's end, where the PC cursor sits) in
     * the editor, ignoring any Phone-side selection or cursor — the PC
     * cannot see it. Any composition is dropped with the cluster.
     */
    fun backspace() {
        val text = value.text
        if (text.isEmpty()) return
        val from = TextEdits.previousGraphemeBoundary(text, text.length)
        value = value.copy(
            text = text.removeRange(from, text.length),
            selection = TextRange(from),
            composition = null,
        )
        textOnPc = value.text
    }

    /**
     * Returns the editor to the mirror after a modifier-combo letter: the
     * letter went out as a key press, not text, so [value] goes back to
     * [textOnPc] and nothing travels as text.
     */
    fun revertToMirror() {
        value = TextFieldValue(textOnPc)
    }

    /**
     * The delta between [textOnPc] and a committed [newText]: a pure
     * function of the retained mirror, so every committed value the IME
     * delivers — typing, deletions (IME Backspace) and autocorrect —
     * replays as the one [TextEdit].
     */
    fun diff(newText: String): TextEdit = TextEdits.diff(textOnPc, newText)
}
