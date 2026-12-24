package id.kemon.ui.touchpad

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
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
