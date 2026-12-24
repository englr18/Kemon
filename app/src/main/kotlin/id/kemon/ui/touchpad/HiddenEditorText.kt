package id.kemon.ui.touchpad

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation

/** The invisible character every typed character is rendered as (U+200B zero-width space). */
internal const val HIDDEN_EDITOR_CHAR = '​'

/**
 * Issue #21 (UX-SPEC A8/Q6): the Keyboard screen's editor is a hidden IME
 * capture surface — committed text goes to the PC as Unicode and is never
 * displayed. This visual transformation renders every character of the
 * internal mirror as [HIDDEN_EDITOR_CHAR]: nothing readable is drawn, while
 * the character count (and so the field's layout and cursor offsets) is
 * unchanged. The mirror text itself still drives the diff in
 * `id.kemon.input.TextEdits` exactly as before; only its rendering is
 * hidden. A zero-width space (rather than a mask glyph) keeps even the
 * characters themselves invisible, and because [TransformedText.text] is
 * what accessibility services receive as the field's editable text,
 * TalkBack reads no typed content either.
 */
internal object HiddenEditorVisualTransformation : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText =
        TransformedText(
            AnnotatedString(HIDDEN_EDITOR_CHAR.toString().repeat(text.length)),
            OffsetMapping.Identity,
        )
}

/**
 * Issue #21 (Q36): with the editor multiline and `ImeAction.None`, the IME
 * shows its return-symbol key and delivers a line break into the value
 * instead of an editor action. This converts any line break (`\n`, `\r`,
 * or `\r\n`) arriving in [incoming] — committed text, paste, or a hardware
 * Enter — into a single Enter press: the returned [HiddenEditorEdit.value]
 * is the mirror with every line break removed (so no literal newline is
 * ever kept), and [HiddenEditorEdit.enters] counts the breaks the IME
 * pressed. The caller sends one Enter key code per press via its existing
 * IME-Enter path (see `onImeEnter`) and clears the mirror, exactly as the
 * panel Enter key does. Text without line breaks passes through unchanged,
 * and [TextFieldValue.composition] is preserved so in-progress composing
 * text is never committed early.
 */
internal data class HiddenEditorEdit(val value: TextFieldValue, val enters: Int)

/** Strips every line break from [incoming]'s text and counts them; see [HiddenEditorEdit]. */
internal fun stripLineBreaks(incoming: TextFieldValue): HiddenEditorEdit {
    val text = incoming.text
    var breaks = 0
    val cleaned = StringBuilder(text.length)
    var i = 0
    while (i < text.length) {
        when (text[i]) {
            '\r' -> {
                breaks++
                if (i + 1 < text.length && text[i + 1] == '\n') i++
            }
            '\n' -> breaks++
            else -> cleaned.append(text[i])
        }
        i++
    }
    if (breaks == 0) return HiddenEditorEdit(incoming, 0)
    val cleanedText = cleaned.toString()
    // Composition ranges index into the original text; dropping line
    // breaks inside a composing region would misalign them, so end the
    // composition (the Enter press clears the mirror right after anyway).
    return HiddenEditorEdit(
        value = incoming.copy(
            text = cleanedText,
            selection = TextRange(
                incoming.selection.start.coerceAtMost(cleanedText.length),
                incoming.selection.end.coerceAtMost(cleanedText.length),
            ),
            composition = null,
        ),
        enters = breaks,
    )
}
