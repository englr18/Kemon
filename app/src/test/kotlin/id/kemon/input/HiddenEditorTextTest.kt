package id.kemon.input

import androidx.compose.ui.text.AnnotatedString
import id.kemon.ui.touchpad.HIDDEN_EDITOR_CHAR
import id.kemon.ui.touchpad.HiddenEditorVisualTransformation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun `empty text stays empty`() {
        val transformed = HiddenEditorVisualTransformation.filter(AnnotatedString(""))
        assertEquals("", transformed.text.text)
    }
}
