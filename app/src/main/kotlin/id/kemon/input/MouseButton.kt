package id.kemon.input

import org.json.JSONObject

/**
 * FR-05: the mouse buttons of the touchpad. The wire name is stable — it is
 * the `button` field of the control channel's `input` payload
 * (docs/protocol/pairing.md, "Clicks").
 */
enum class MouseButton(val wireName: String) {
    Left("left"),
    Right("right");

    companion object {
        fun fromWireName(name: String): MouseButton? =
            entries.firstOrNull { it.wireName == name }
    }
}

/**
 * The `input` payload sent on the reliable control channel:
 * `{"kind":"mouse","button":"left","down":true}`. Text and special keys
 * reuse the same `kind`-tagged shape in later FRs.
 */
internal fun mousePayload(button: MouseButton, down: Boolean): String =
    JSONObject()
        .put("kind", "mouse")
        .put("button", button.wireName)
        .put("down", down)
        .toString()

/**
 * FR-07: the `input` payload for committed keyboard text:
 * `{"kind":"text","text":"café 😀","deleteBefore":0}`. The text is sent as
 * Unicode characters, never as host keycodes, so the PC keyboard layout
 * does not change the result (SPEC section 5). [deleteBefore] is the number
 * of grapheme clusters the preceding local edit removed (backspace,
 * autocorrect), replayed on the PC before the insertion.
 */
internal fun textPayload(text: String, deleteBefore: Int): String =
    JSONObject()
        .put("kind", "text")
        .put("text", text)
        .put("deleteBefore", deleteBefore)
        .toString()

/** The movement channel listens on the control port + 1 (docs/protocol/pairing.md). */
const val MOVEMENT_PORT_OFFSET: Int = 1