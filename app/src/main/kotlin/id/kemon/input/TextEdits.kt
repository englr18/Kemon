package id.kemon.input

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import org.json.JSONObject
import java.text.BreakIterator

/**
 * One committed IME edit, ready to replay on the PC: [deleteBefore]
 * grapheme clusters are deleted first (one Backspace press per cluster —
 * an emoji with a ZWJ sequence, or a letter with combining marks, is one
 * cluster), then [text] is inserted verbatim as Unicode.
 *
 * The generated `toString` would print the typed text, so it is redacted:
 * typed text must never reach a log (SPEC section 12).
 */
data class TextEdit(val text: String, val deleteBefore: Int) {
    val isEmpty: Boolean get() = deleteBefore == 0 && text.isEmpty()

    override fun toString(): String =
        "TextEdit(text=<redacted>, deleteBefore=$deleteBefore)"
}

/**
 * The `input` payload for a committed text edit on the control channel:
 * `{"kind":"text","text":"café 😀","deleteBefore":0}`. The text is sent as
 * Unicode characters, never as host keycodes, so the PC keyboard layout
 * does not change the result (SPEC section 5).
 */
internal fun textPayload(text: String, deleteBefore: Int): String =
    JSONObject()
        .put("kind", "text")
        .put("text", text)
        .put("deleteBefore", deleteBefore)
        .toString()

/**
 * FR-07: the difference between what the keyboard field already sent
 * ([alreadySent]) and its new committed value ([now]), expressed as the
 * edit that turns the former into the latter *at the end of the PC text*:
 * only the common prefix is kept, the old suffix is deleted (Backspaces)
 * and the new suffix inserted. A prefix/suffix diff would be smaller, but
 * the PC cursor sits at the end of the sent text — a mid-field insertion
 * replayed as a bare insertion would land in the wrong place, so the
 * suffix is re-sent. That model assumes the PC cursor stays at the end of
 * the sent text in the same field; moving focus on the PC is a known 1.0
 * limitation of the mirror model (the Phone cannot see the PC cursor).
 *
 * The field's text is transient UI state only — never persisted or logged.
 */
object TextEdits {
    /** Mirror bound: past this many chars the oldest clusters are dropped. */
    const val MAX_MIRROR_CHARS: Int = 8_192

    /** Clusters kept when the mirror is trimmed to [MAX_MIRROR_CHARS]. */
    const val KEPT_CLUSTERS_AFTER_TRIM: Int = 4_096

    fun diff(alreadySent: String, now: String): TextEdit {
        if (alreadySent == now) return TextEdit("", 0)

        val oldClusters = clusters(alreadySent)
        val newClusters = clusters(now)

        var prefix = 0
        val maxPrefix = minOf(oldClusters.size, newClusters.size)
        while (prefix < maxPrefix && oldClusters[prefix] == newClusters[prefix]) prefix++

        val deleted = oldClusters.size - prefix
        val inserted = newClusters.subList(prefix, newClusters.size).joinToString("")
        return TextEdit(text = inserted, deleteBefore = deleted)
    }

    /**
     * Bound the in-memory mirror: when [text] grows past [MAX_MIRROR_CHARS],
     * drop its oldest grapheme clusters (already sent to the PC, so dropping
     * them from the Phone-side mirror changes nothing there) and return the
     * remainder with the number of chars dropped, for selection adjustment.
     * Whole clusters only — a surrogate pair is never split.
     */
    fun trimMirror(text: String): Pair<String, Int> {
        if (text.length <= MAX_MIRROR_CHARS) return text to 0
        val all = clusters(text)
        if (all.size <= KEPT_CLUSTERS_AFTER_TRIM) return text to 0
        val kept = all.subList(all.size - KEPT_CLUSTERS_AFTER_TRIM, all.size).joinToString("")
        return kept to (text.length - kept.length)
    }

    /**
     * FR-08 mirror sync: the grapheme-cluster boundary before [offset]
     * (or [offset] itself at the start) — the local half of a Backspace
     * press, which deletes one cluster before the mirror's end.
     */
    fun previousGraphemeBoundary(text: String, offset: Int): Int {
        val clamped = offset.coerceIn(0, text.length)
        if (clamped == 0) return 0
        val iterator = BreakIterator.getCharacterInstance()
        iterator.setText(text)
        var boundary = iterator.first()
        var next = iterator.next()
        while (next != BreakIterator.DONE && next < clamped) {
            boundary = next
            next = iterator.next()
        }
        return boundary
    }

    /**
     * Issue #21 (UX-SPEC A8/Q6): the Keyboard screen's editor is a hidden IME
     * capture surface — committed text goes to the PC as Unicode and is never
     * displayed. This visual transformation renders every character of the
     * internal mirror as a zero-width space: nothing readable is drawn, while
     * the character count (and so the field's layout and cursor offsets) is
     * unchanged. The mirror text itself still drives [diff] exactly as before;
     * only its rendering is hidden. A zero-width space (rather than a mask
     * glyph) keeps even the *length* of the typed text invisible, and because
     * [TransformedText.text] is what accessibility services receive as the
     * field's editable text, TalkBack reads no typed content either.
     */
    object HiddenEditorVisualTransformation : VisualTransformation {
        override fun filter(text: AnnotatedString): TransformedText =
            TransformedText(
                AnnotatedString("​".repeat(text.length)),
                OffsetMapping.Identity,
            )
    }

    private fun clusters(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val iterator = BreakIterator.getCharacterInstance()
        iterator.setText(text)
        val result = mutableListOf<String>()
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            result += text.substring(start, end)
            start = end
            end = iterator.next()
        }
        return result
    }
}
