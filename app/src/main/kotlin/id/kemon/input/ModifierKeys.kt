package id.kemon.input

/**
 * FR-09: the modifier-button state for one keyboard row — pure decision
 * logic, wired to pointers by the keyboard UI:
 *
 * - Touch-down on a released modifier presses it ([sendDown]); lift
 *   releases it ([sendUp]), exactly like every other key button.
 * - A quick double-tap **latches** the modifier: the second tap's lift
 *   sends no release, so the modifier stays down on the PC without a
 *   finger on it (SPEC section 11: "double-tap to latch a modifier").
 * - A tap on a latched modifier unlatches it (release on touch-down).
 * - [releaseAll] turns everything off: keyboard disposal, a reconnect,
 *   anything that leaves composition. The agent releases held modifiers
 *   on Session end too (SPEC section 8) — this side must not disagree.
 *
 * A modifier active with a finger on it or latched is [active]; the
 * keyboard uses that to decide whether a committed letter is a key
 * combination (see [ModifierCombos]).
 */
class ModifierKeys(
    private val sendDown: (Modifier) -> Unit,
    private val sendUp: (Modifier) -> Unit,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    /** Pressed by a finger right now. */
    private val pressed = mutableSetOf<Modifier>()

    /** Latched by a double-tap: down on the PC without a finger on it. */
    private val latched = mutableSetOf<Modifier>()

    /** When the current press of each modifier started. */
    private val pressStart = mutableMapOf<Modifier, Long>()

    /** When each modifier's previous quick tap lifted. */
    private val lastTapLift = mutableMapOf<Modifier, Long>()

    /** Modifiers currently held down on the PC (finger or latch). */
    val active: Set<Modifier>
        get() = pressed + latched

    /** Touch-down: press, unlatch, or ignore a repeat press. */
    fun onDown(modifier: Modifier) {
        if (latched.remove(modifier)) {
            // A tap on a latched modifier unlatches it right away.
            sendUp(modifier)
            lastTapLift.remove(modifier)
            return
        }
        if (!pressed.add(modifier)) return
        pressStart[modifier] = nowMs()
        sendDown(modifier)
    }

    /** Lift: release, or latch when this ends a second quick tap. */
    fun onUp(modifier: Modifier) {
        if (!pressed.remove(modifier)) return
        val downAt = pressStart.remove(modifier) ?: return sendUp(modifier)
        val now = nowMs()
        if (now - downAt <= QUICK_PRESS_MS) {
            val liftAt = lastTapLift[modifier]
            if (liftAt != null && downAt - liftAt <= DOUBLE_TAP_MS) {
                // Second quick tap: latch — keep the modifier down, no release.
                latched += modifier
                lastTapLift.remove(modifier)
                return
            }
            lastTapLift[modifier] = now
        }
        sendUp(modifier)
    }

    /** Release everything exactly once each (disposal, transport change). */
    fun releaseAll() {
        for (modifier in pressed) sendUp(modifier)
        for (modifier in latched) sendUp(modifier)
        pressed.clear()
        latched.clear()
        pressStart.clear()
        lastTapLift.clear()
    }

    companion object {
        /**
         * A press shorter than this is a tap. A deliberate hold lasts
         * longer, so only taps can build a double-tap.
         */
        const val QUICK_PRESS_MS: Long = 300

        /** Two taps within this gap count as a double-tap and latch. */
        const val DOUBLE_TAP_MS: Long = 500
    }
}

/**
 * FR-09: which committed keyboard edits are key combinations. While a
 * modifier is [active][ModifierKeys.active] (held or latched), ONE
 * committed ASCII letter travels as a letter key press/release pair — a
 * real key press on the PC, so it combines with the held modifier
 * (Ctrl+C, Win+D, Ctrl+Alt+T; docs/protocol/pairing.md, "Modifiers and letters (FR-09)").
 *
 * Everything else replays through the normal FR-07 text path: multi-letter
 * or autocorrected insertions, deletions, and any non-ASCII character —
 * sending those as key codes would fire a burst of shortcuts instead.
 * Uppercase ASCII is normalised to lowercase: virtual keys carry no case,
 * the held Shift (or the PC layout) supplies it.
 */
object ModifierCombos {
    /** The letter key for [edit] while [active] modifiers are held, if any. */
    fun letterKeyFor(edit: TextEdit, active: Set<Modifier>): Char? {
        if (active.isEmpty() || edit.deleteBefore != 0) return null
        if (edit.text.length != 1) return null
        val letter = edit.text[0].lowercaseChar()
        return letter.takeIf { it in 'a'..'z' }
    }
}
