package id.kemon.input

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModifierTest {

    /** FR-09: every modifier in the requirement round-trips its wire name. */
    @Test
    fun `each FR-09 modifier has a stable wire name`() {
        assertEquals(
            listOf("ctrl", "alt", "shift", "win"),
            Modifier.entries.map { it.wireName },
        )
        for (modifier in Modifier.entries) {
            assertEquals(modifier, Modifier.fromWireName(modifier.wireName))
        }
        // "Super" is the Linux name but the wire name is settled: "win".
        assertNull(Modifier.fromWireName("super"))
        assertNull(Modifier.fromWireName("escape"))
        assertNull(Modifier.fromWireName(""))
    }

    /**
     * FR-09: modifiers and letters ride the same `kind:"key"` payload shape
     * as FR-08 special keys (docs/protocol/pairing.md, "Modifiers and letters (FR-09)") — key
     * codes, never characters or text.
     */
    @Test
    fun `modifier and letter payloads are kind key json with the down state`() {
        val down = JSONObject(modifierPayload(Modifier.Ctrl, down = true))
        assertEquals("key", down.getString("kind"))
        assertEquals("ctrl", down.getString("key"))
        assertEquals(true, down.getBoolean("down"))

        val up = JSONObject(modifierPayload(Modifier.Win, down = false))
        assertEquals("key", up.getString("kind"))
        assertEquals("win", up.getString("key"))
        assertEquals(false, up.getBoolean("down"))

        val letter = JSONObject(letterPayload('c', down = true))
        assertEquals("key", letter.getString("kind"))
        assertEquals("c", letter.getString("key"))
        assertEquals(true, letter.getBoolean("down"))

        val letterUp = JSONObject(letterPayload('z', down = false))
        assertEquals("key", letterUp.getString("kind"))
        assertEquals("z", letterUp.getString("key"))
        assertEquals(false, letterUp.getBoolean("down"))
    }
}
