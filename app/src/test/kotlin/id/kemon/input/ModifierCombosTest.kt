package id.kemon.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModifierCombosTest {

    private val active = setOf(Modifier.Ctrl)
    private val none = emptySet<Modifier>()

    @Test
    fun `a single ascii letter while a modifier is active is a combo key`() {
        // Ctrl+C, Win+D, Ctrl+Alt+T — the letter of the combination.
        assertEquals('c', ModifierCombos.letterKeyFor(TextEdit("c", 0), active))
        assertEquals('d', ModifierCombos.letterKeyFor(TextEdit("d", 0), setOf(Modifier.Win)))
        assertEquals(
            't',
            ModifierCombos.letterKeyFor(TextEdit("t", 0), setOf(Modifier.Ctrl, Modifier.Alt)),
        )
    }

    @Test
    fun `uppercase ascii normalises to the lowercase key`() {
        // Virtual keys carry no case; a real Shift supplies it on the PC.
        assertEquals('c', ModifierCombos.letterKeyFor(TextEdit("C", 0), active))
    }

    @Test
    fun `without an active modifier nothing is a combo`() {
        assertNull(ModifierCombos.letterKeyFor(TextEdit("c", 0), none))
    }

    @Test
    fun `edits that delete first are not combos`() {
        // Autocorrect replacement ("cat" -> "ca"): deleting the old suffix
        // first is a text replay, never a burst of shortcuts.
        assertNull(ModifierCombos.letterKeyFor(TextEdit("a", 1), active))
        assertNull(ModifierCombos.letterKeyFor(TextEdit("", 2), active))
    }

    @Test
    fun `multi character or non ascii insertions are not combos`() {
        assertNull(ModifierCombos.letterKeyFor(TextEdit("cat", 0), active))
        assertNull(ModifierCombos.letterKeyFor(TextEdit("é", 0), active))
        assertNull(ModifierCombos.letterKeyFor(TextEdit("1", 0), active))
        assertNull(ModifierCombos.letterKeyFor(TextEdit(" ", 0), active))
        assertNull(ModifierCombos.letterKeyFor(TextEdit("", 0), active))
    }
}
