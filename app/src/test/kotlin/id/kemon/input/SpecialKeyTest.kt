package id.kemon.input

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpecialKeyTest {

    /** FR-08: every key in the requirement round-trips its wire name. */
    @Test
    fun `each FR-08 special key has a stable wire name`() {
        assertEquals(
            listOf(
                "escape", "tab", "enter", "backspace", "delete",
                "home", "end", "pageUp", "pageDown",
                "arrowUp", "arrowDown", "arrowLeft", "arrowRight",
            ),
            SpecialKey.entries.map { it.wireName },
        )
        for (key in SpecialKey.entries) {
            assertEquals(key, SpecialKey.fromWireName(key.wireName))
        }
        // F1-F12 are 1.1 (FR-13), not part of FR-08.
        assertNull(SpecialKey.fromWireName("f1"))
        assertNull(SpecialKey.fromWireName("ctrl"))
    }

    @Test
    fun `payload is kind-tagged json with the key code and down state`() {
        val down = JSONObject(specialKeyPayload(SpecialKey.Escape, down = true))
        assertEquals("key", down.getString("kind"))
        assertEquals("escape", down.getString("key"))
        assertEquals(true, down.getBoolean("down"))

        val up = JSONObject(specialKeyPayload(SpecialKey.ArrowRight, down = false))
        assertEquals("key", up.getString("kind"))
        assertEquals("arrowRight", up.getString("key"))
        assertEquals(false, up.getBoolean("down"))
    }
}
