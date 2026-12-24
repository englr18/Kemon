package id.kemon.input

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import id.kemon.ui.touchpad.HIDDEN_EDITOR_CHAR
import id.kemon.ui.touchpad.HiddenEditorVisualTransformation
import id.kemon.ui.touchpad.stripLineBreaks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenEditorTextTest {

    @Test
    fun `typed text renders as no readable characters`() {
        val typed = "café secret 😀"
        val transformed = HiddenEditorVisualTransformation.filter(AnnotatedString(typed))

        // No typed character survives into the rendered text (issue #21, AC1):
        // every rendered char is the invisible hidden-editor char.
        assertTrue(transformed.text.all { it == HIDDEN_EDITOR_CHAR })
        assertFalse(transformed.text.contains("secret"))
        // Length is preserved, so the field's layout/cursor math is unchanged.
        assertEquals(typed.length, transformed.text.length)
    }

    @Test
    fun `offsets map one to one`() {
        val transformed = HiddenEditorVisualTransformation.filter(AnnotatedString("héllo😀"))
        for (offset in 0..transformed.text.length) {
            assertEquals(offset, transformed.offsetMapping.originalToTransformed(offset))
            assertEquals(offset, transformed.offsetMapping.transformedToOriginal(offset))
        }
    }

    @Test
    fun `a typed return is one Enter press and never kept in the mirror`() {
        val edit = stripLineBreaks(TextFieldValue("hello\n"))
        assertEquals(1, edit.enters)
        assertEquals("hello", edit.value.text)
    }

    @Test
    fun `line breaks anywhere are stripped and counted, CRLF as one break`() {
        val edit = stripLineBreaks(TextFieldValue("a\nb\r\nc\rd"))
        assertEquals(3, edit.enters)
        assertEquals("abcd", edit.value.text)
        assertFalse(edit.value.text.contains('\n'))
        assertFalse(edit.value.text.contains('\r'))
    }

    @Test
    fun `ordinary committed text passes through unchanged`() {
        val incoming = TextFieldValue("café 😀 secret", TextRange(3))
        val edit = stripLineBreaks(incoming)
        assertEquals(0, edit.enters)
        assertEquals(incoming, edit.value)
    }

    @Test
    fun `a line break inside composing text ends the composition`() {
        val incoming = TextFieldValue(
            text = "ca\n",
            selection = TextRange(3),
            composition = TextRange(0, 3),
        )
        val edit = stripLineBreaks(incoming)
        assertEquals(1, edit.enters)
        assertEquals("ca", edit.value.text)
        assertNull(edit.value.composition)
    }

    @Test
    fun `empty text stays empty`() {
        val transformed = HiddenEditorVisualTransformation.filter(AnnotatedString(""))
        assertEquals("", transformed.text.text)
    }
}
