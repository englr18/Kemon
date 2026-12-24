package id.kemon.input

import androidx.compose.ui.text.AnnotatedString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenEditorTextTest {

    @Test
    fun `typed text renders as no readable characters`() {
        val typed = "café secret 😀"
        val transformed = TextEdits.HiddenEditorVisualTransformation.filter(AnnotatedString(typed))

        // No typed character survives into the rendered text (issue #21, AC1):
        // every rendered char is a zero-width space, so nothing is readable.
        assertTrue(transformed.text.all { it == '​' })
        assertFalse(transformed.text.contains("secret"))
        // Length is preserved, so the field's layout/cursor math is unchanged.
        assertEquals(typed.length, transformed.text.length)
    }

    @Test
    fun `offsets map one to one`() {
        val transformed = TextEdits.HiddenEditorVisualTransformation.filter(AnnotatedString("héllo😀"))
        for (offset in 0..transformed.text.length) {
            assertEquals(offset, transformed.offsetMapping.originalToTransformed(offset))
            assertEquals(offset, transformed.offsetMapping.transformedToOriginal(offset))
        }
    }

    @Test
    fun `empty text stays empty`() {
        val transformed = TextEdits.HiddenEditorVisualTransformation.filter(AnnotatedString(""))
        assertEquals("", transformed.text.text)
    }
}
