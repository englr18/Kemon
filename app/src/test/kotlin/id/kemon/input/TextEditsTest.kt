package id.kemon.input

import org.junit.Assert.assertEquals
import org.junit.Test

class TextEditsTest {

    @Test
    fun `typed ascii is inserted verbatim`() {
        assertEquals(TextEdit(backspaces = 0, text = "hello"), TextEdits.diff("", "hello"))
        assertEquals(TextEdit(backspaces = 0, text = "o"), TextEdits.diff("hell", "hello"))
    }

    @Test
    fun `accented letters and combining marks insert as typed`() {
        // Precomposed accented letter and e + combining acute.
        assertEquals(TextEdit(0, "café"), TextEdits.diff("", "café"))
        assertEquals(TextEdit(0, "é"), TextEdits.diff("", "é"))
    }

    @Test
    fun `emoji insert whole, including surrogate pairs and ZWJ sequences`() {
        assertEquals(TextEdit(0, "😀"), TextEdits.diff("", "😀"))
        assertEquals(TextEdit(0, "👩‍💻"), TextEdits.diff("hi ", "hi 👩‍💻"))
    }

    @Test
    fun `deleting an emoji is one backspace, not one per UTF-16 unit`() {
        assertEquals(TextEdit(backspaces = 1, text = ""), TextEdits.diff("hi 😀", "hi "))
        assertEquals(TextEdit(backspaces = 1, text = ""), TextEdits.diff("a👩‍💻", "a"))
    }

    @Test
    fun `autocorrect replacement deletes the old middle then inserts the new one`() {
        // Common prefix "c" and suffix "t": delete "a", insert "u".
        assertEquals(
            TextEdit(backspaces = 1, text = "u"),
            TextEdits.diff("cat", "cut"),
        );
        // "wrld" -> "world" shares the "rld" suffix, so it is a pure insert.
        assertEquals(
            TextEdit(backspaces = 0, text = "o"),
            TextEdits.diff("hello wrld", "hello world"),
        )
    }

    @Test
    fun `insertion in the middle deletes nothing`() {
        assertEquals(TextEdit(backspaces = 0, text = "X"), TextEdits.diff("abcd", "abXcd"))
    }

    @Test
    fun `no change is an empty edit`() {
        assertEquals(TextEdit(0, ""), TextEdits.diff("same", "same"))
        assertEquals(TextEdit(0, ""), TextEdits.diff("", ""))
    }

    @Test
    fun `clearing the field deletes every cluster`() {
        assertEquals(TextEdit(backspaces = 3, text = ""), TextEdits.diff("a😀b", ""))
    }
}
