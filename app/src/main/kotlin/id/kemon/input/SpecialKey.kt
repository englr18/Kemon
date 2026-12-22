package id.kemon.input

import org.json.JSONObject

/**
 * FR-08: the special keys of the keyboard row (SPEC section 11). The wire
 * name is the stable `key` field of the control channel's `input` payload
 * (docs/protocol/pairing.md, "Special keys"). Keys travel as key codes,
 * never as characters, so the PC keyboard layout cannot alter them
 * (SPEC section 5); the F1-F12 function row is 1.1 (FR-13).
 */
enum class SpecialKey(val wireName: String) {
    Escape("escape"),
    Tab("tab"),
    Enter("enter"),
    Backspace("backspace"),
    Delete("delete"),
    Home("home"),
    End("end"),
    PageUp("pageUp"),
    PageDown("pageDown"),
    ArrowUp("arrowUp"),
    ArrowDown("arrowDown"),
    ArrowLeft("arrowLeft"),
    ArrowRight("arrowRight");

    companion object {
        fun fromWireName(name: String): SpecialKey? =
            entries.firstOrNull { it.wireName == name }
    }
}

/**
 * The `input` payload sent on the reliable control channel:
 * `{"kind":"key","key":"escape","down":true}`. A press (`down = true`) is
 * held inside the Session until its release, exactly like a mouse button;
 * a new Session starts with no held keys (SPEC section 8).
 */
internal fun specialKeyPayload(key: SpecialKey, down: Boolean): String =
    JSONObject()
        .put("kind", "key")
        .put("key", key.wireName)
        .put("down", down)
        .toString()
