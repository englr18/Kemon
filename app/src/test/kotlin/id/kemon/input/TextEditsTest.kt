package id.kemon.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class TextEditsTest {

    @Test
    fun `typed ascii is inserted verbatim`() {
        assertEquals(TextEdit(text = "hello", deleteBefore = 0), TextEdits.diff("", "hello"))
        assertEquals(TextEdit(text = "o", deleteBefore = 0), TextEdits.diff("hell", "hello"))
    }

    @Test
    fun `accented letters and combining marks insert as typed`() {
        // Precomposed accented letter and e + combining acute.
        assertEquals(TextEdit("café", 0), TextEdits.diff("", "café"))
        assertEquals(TextEdit("é", 0), TextEdits.diff("", "é"))
    }

    @Test
    fun `emoji insert whole, including surrogate pairs and ZWJ sequences`() {
        assertEquals(TextEdit("😀", 0), TextEdits.diff("", "😀"))
        assertEquals(TextEdit("👩‍💻", 0), TextEdits.diff("hi ", "hi 👩‍💻"))
    }

    @Test
    fun `deleting an emoji is one backspace, not one per UTF-16 unit`() {
        assertEquals(TextEdit(text = "", deleteBefore = 1), TextEdits.diff("hi 😀", "hi "))
        assertEquals(TextEdit(text = "", deleteBefore = 1), TextEdits.diff("a👩‍💻", "a"))
    }

    @Test
    fun `an edit before the end deletes and re-sends the old suffix`() {
        // The PC cursor sits at the end of the sent text, so a mid-field
        // change must delete the old suffix and insert the new one —
        // a bare insertion would land at the wrong place.
        assertEquals(TextEdit(text = "Xcd", deleteBefore = 2), TextEdits.diff("abcd", "abXcd"))
        // Autocorrect "cat" -> "cut": common prefix "c" only.
        assertEquals(TextEdit(text = "ut", deleteBefore = 2), TextEdits.diff("cat", "cut"))
        // "wrld" -> "world" shares only the prefix "hello w" under the
        // end-of-text model: delete "rld", insert "orld".
        assertEquals(TextEdit(text = "orld", deleteBefore = 3), TextEdits.diff("hello wrld", "hello world"))
    }

    @Test
    fun `no change is an empty edit`() {
        assertEquals(TextEdit("", 0), TextEdits.diff("same", "same"))
        assertEquals(TextEdit("", 0), TextEdits.diff("", ""))
    }

    @Test
    fun `clearing the field deletes every cluster`() {
        assertEquals(TextEdit(text = "", deleteBefore = 3), TextEdits.diff("a😀b", ""))
    }

    @Test
    fun `the mirror is bounded without splitting a cluster`() {
        val short = "hello 😀"
        assertEquals(short to 0, TextEdits.trimMirror(short))

        val longAscii = "a".repeat(9_000) + "😀"
        val (trimmedAscii, droppedAscii) = TextEdits.trimMirror(longAscii)
        // Last 4096 clusters kept: 4095 'a' + the emoji (2 UTF-16 units).
        assertEquals(4_095 + 2, trimmedAscii.length)
        assertEquals(longAscii.length - trimmedAscii.length, droppedAscii)
        assertEquals("😀", trimmedAscii.takeLast(2))

        val emojis = "😀".repeat(5_000) // 10_000 chars, 5_000 clusters
        val (trimmed, dropped) = TextEdits.trimMirror(emojis)
        assertEquals("😀".repeat(4_096), trimmed)
        assertEquals(1_808, dropped) // 904 dropped clusters x 2 UTF-16 units
    }

    /**
     * FR-08 mirror sync: the Backspace/Delete/arrow/Home/End buttons act on
     * the PC by key code and mirror the same edit locally, one grapheme
     * cluster at a time (an emoji ZWJ sequence is one step, never split).
     */
    @Test
    fun `grapheme boundaries step one cluster at a time`() {
        val text = "a😀👩‍💻b" // clusters: a | 😀 | 👩‍💻 | b
        assertEquals(1, TextEdits.previousGraphemeBoundary(text, 3)) // 😀 is UTF-16 pair at 1..3
        assertEquals(0, TextEdits.previousGraphemeBoundary(text, 1))
        assertEquals(0, TextEdits.previousGraphemeBoundary(text, 0))
        assertEquals(3, TextEdits.nextGraphemeBoundary(text, 1))
        assertEquals(8, TextEdits.nextGraphemeBoundary(text, 3)) // 👩‍💻 is 5 UTF-16 units
        assertEquals(text.length, TextEdits.nextGraphemeBoundary(text, text.length))
        // Cursor just before `b` (offset 8): Backspace deletes the whole
        // 👩‍💻 cluster (3..8), landing at 3.
        assertEquals(3, TextEdits.previousGraphemeBoundary(text, text.length - 1))
    }

    @Test
    fun `typed text never appears in a string representation`() {
        val rendered = TextEdit(text = "secret 😀", deleteBefore = 2).toString()
        assertFalse(rendered.contains("secret"))
        assertFalse(rendered.contains("😀"))
    }
}
