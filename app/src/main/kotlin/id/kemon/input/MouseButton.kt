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
 * `{"kind":"mouse","button":"left","down":true}`. Text payloads live with
 * [TextEdits] (`textPayload`); special keys reuse the same `kind`-tagged
 * shape in later FRs.
 */
internal fun mousePayload(button: MouseButton, down: Boolean): String =
    JSONObject()
        .put("kind", "mouse")
        .put("button", button.wireName)
        .put("down", down)
        .toString()

/** The movement channel listens on the control port + 1 (docs/protocol/pairing.md). */
const val MOVEMENT_PORT_OFFSET: Int = 1