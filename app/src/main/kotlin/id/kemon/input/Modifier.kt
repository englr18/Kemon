package id.kemon.input

import org.json.JSONObject

/**
 * FR-09: a held modifier (Ctrl, Alt, Shift, Win/Super). Sent as a key code
 * on the reliable control channel — the same `kind:"key"` payload as FR-08
 * special keys — so the PC keyboard layout cannot alter it (SPEC section 5)
 * and a press stays held inside the Session until its release, a new
 * Session, or connection loss (SPEC section 8).
 *
 * Combinations are emergent: the Phone presses the modifier first, so the
 * PC key state already holds it down when the partner key arrives.
 */
enum class Modifier(val wireName: String) {
    Ctrl("ctrl"),
    Alt("alt"),
    Shift("shift"),
    Win("win");

    companion object {
        fun fromWireName(name: String): Modifier? =
            entries.firstOrNull { it.wireName == name }
    }
}

/**
 * The `input` payload for one FR-08/FR-09 key code:
 * `{"kind":"key","key":"escape","down":true}`. The `key` is the stable wire
 * name of a special key, a modifier, or one lowercase ASCII letter (a-z) —
 * key codes, never characters, so the PC layout cannot change the result
 * (docs/protocol/pairing.md, "Modifiers and letters (FR-09)").
 */
internal fun keyPayload(keyName: String, down: Boolean): String =
    JSONObject()
        .put("kind", "key")
        .put("key", keyName)
        .put("down", down)
        .toString()

/** FR-09: a modifier press (`down = true`) or release as a key code. */
internal fun modifierPayload(modifier: Modifier, down: Boolean): String =
    keyPayload(modifier.wireName, down)

/**
 * FR-09: one ASCII letter key (`a`-`z`) press or release — the partner of
 * a combination such as Ctrl+C, sent while a modifier is active so it
 * combines with the held modifier. The name of a letter key is the letter
 * itself.
 */
internal fun letterPayload(letter: Char, down: Boolean): String =
    keyPayload(letter.toString(), down)
