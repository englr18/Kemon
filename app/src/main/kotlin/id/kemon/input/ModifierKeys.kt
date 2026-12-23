package id.kemon.input

/**
 * The visible state of one modifier button (UX-SPEC section 3, issue #20).
 *
 * Priority when several apply: [Pressed] (a finger is down) outranks
 * [Latched]/[Armed] — the button is being touched right now.
 */
enum class ModifierState {
    /** Inactive: no finger, no arming, no latch. */
    None,

    /** One-shot armed by a single tap: applies to the next key, then releases. */
    Armed,

    /** Latched by a double-tap: applies to each following key until tapped again. */
    Latched,

    /** Finger-held (momentary): the modifier is down on the PC until lift. */
    Pressed,
}

/**
 * FR-09 / UX-SPEC section 3 (Q7/Q35/Q36/Q37, review fix 6): the modifier
 * state model — pure decision logic, wired to pointers by the keyboard UI:
 *
 * - **Finger-held (momentary):** touch-down on a released modifier presses
 *   it on the PC ([sendDown]) and lift releases it ([sendUp]), exactly like
 *   every other key button. A deliberate finger-held Win alone may open
 *   Start on lift.
 * - **One-shot (armed):** a single tap arms the modifier. The tap does send
 *   the physical press on touch-down and its release on lift (that is what
 *   a quick physical tap does), but arming itself sends nothing further —
 *   the *armed* press goes out only together with the next committed ASCII
 *   letter or panel special key ([beginCombination] / [endCombination])
 *   and is released right after that key. Tapping the armed modifier again
 *   after the 300 ms double-tap window cancels it.
 * - **Latched:** a double-tap (second tap down within 300 ms of the first
 *   tap's lift) latches the modifier — the second tap sends no press at
 *   all, so double-tapping Win never opens Start. Each following key is
 *   pressed with the modifier down, with nothing sent for the latch itself.
 *   Tapping the latched modifier unlatches it (nothing sent).
 *
 * Several modifiers may be active at once (Ctrl+Alt+T): a combination
 * presses all of them together with the key and consumes all active
 * one-shots; latches and finger-holds persist.
 *
 * [onLeaveKeyboard] (mode switch or Back) clears one-shot arming and
 * preserves latches (visibly latched on return, inert for Touchpad input);
 * [releaseAll] (Session end/reconnect, disposal) clears everything and
 * releases only the modifiers actually down on the PC.
 */
class ModifierKeys(
    private val sendDown: (Modifier) -> Unit,
    private val sendUp: (Modifier) -> Unit,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    /** Finger down right now on a *real* press: down on the PC since touch-down. */
    private val pressed = mutableSetOf<Modifier>()

    /**
     * Fingers down on an *armed* modifier inside the double-tap window: the
     * second half of a double-tap. Rendered as [ModifierState.Pressed] (the
     * finger is on it) but nothing is sent to the PC — the latch lands on
     * lift, so a Win double-tap never opens Start.
     */
    private val shadowPressed = mutableSetOf<Modifier>()

    /** One-shot armed by a single tap: nothing more is sent until its key commits. */
    private val armed = mutableSetOf<Modifier>()

    /** Latched by a double-tap: nothing sent until each following key commits. */
    private val latched = mutableSetOf<Modifier>()

    /** When each press of a modifier started (tap-duration decisions). */
    private val pressStart = mutableMapOf<Modifier, Long>()

    /**
     * When each armed modifier's arming tap lifted. The double-tap window
     * (second tap down within this + [DOUBLE_TAP_WINDOW_MS]) turns an armed
     * modifier latched; a tap down after it cancels instead (AC6).
     */
    private val armLift = mutableMapOf<Modifier, Long>()

    /**
     * Modifiers this [ModifierKeys] instance pressed for the combination
     * currently being sent, in press order, or null when none is in flight.
     * [endCombination] releases exactly these and consumes their one-shots.
     */
    private var combination: List<Modifier>? = null

    /** Modifiers that apply to the next key (finger-held, armed or latched). */
    val active: Set<Modifier>
        get() = pressed + armed + latched

    /** The visible [ModifierState] of [modifier] (Pressed outranks the rest). */
    fun stateOf(modifier: Modifier): ModifierState = when {
        modifier in pressed || modifier in shadowPressed -> ModifierState.Pressed
        modifier in latched -> ModifierState.Latched
        modifier in armed -> ModifierState.Armed
        else -> ModifierState.None
    }

    /**
     * Touch-down. What happens depends on the modifier's current state:
     *
     * - Latched: unlatch immediately (nothing sent — a latch never pressed
     *   anything by itself). The lift of this touch is a no-op.
     * - Armed: decided by timing — down within [DOUBLE_TAP_WINDOW_MS] of
     *   the arming tap's lift starts the second half of a double-tap
     *   (shadow press: nothing sent; the latch lands on lift); down after
     *   the window cancels the arming with a real press+release, like any
     *   physical tap (AC6: two independent taps).
     * - Released: a finger press — down on the PC now. A quick lift arms
     *   (see [onUp]); a long hold stays momentary.
     */
    fun onDown(modifier: Modifier) {
        if (latched.remove(modifier)) {
            // Tapping a latched modifier unlatches it. No press was ever
            // sent for the latch, so nothing to release.
            armLift.remove(modifier)
            return
        }
        if (modifier in armed) {
            val liftedAt = armLift[modifier]
            if (liftedAt == null || nowMs() - liftedAt > DOUBLE_TAP_WINDOW_MS) {
                // Independent tap after the window: cancel the arming. This
                // touch is a fresh real press; its quick lift re-arms (AC6).
                armed.remove(modifier)
                armLift.remove(modifier)
                if (!pressed.add(modifier)) return
                pressStart[modifier] = nowMs()
                sendDown(modifier)
            } else {
                // Second half of a double-tap: shadow press, nothing sent.
                shadowPressed += modifier
                pressStart[modifier] = nowMs()
            }
            return
        }
        if (!pressed.add(modifier)) return
        pressStart[modifier] = nowMs()
        sendDown(modifier)
    }

    /**
     * Lift: release, arm, latch, or no-op, depending on how the press began.
     *
     * - Real press (finger-held, or the cancelling tap): release it on the
     *   PC; a quick lift (< [TAP_MAX_MS]) then arms the modifier — arming
     *   itself sends nothing further. A long hold simply releases.
     * - Shadow press (second half of a double-tap): latch — the modifier
     *   becomes latched, nothing sent ever.
     * - Anything else (unlatch touches, disposal, repeat lifts): no-op.
     */
    fun onUp(modifier: Modifier) {
        if (shadowPressed.remove(modifier)) {
            pressStart.remove(modifier)
            armed.remove(modifier)
            armLift.remove(modifier)
            latched += modifier
            return
        }
        if (!pressed.remove(modifier)) return
        val downAt = pressStart.remove(modifier) ?: return sendUp(modifier)
        val now = nowMs()
        sendUp(modifier)
        if (now - downAt <= TAP_MAX_MS) {
            armed += modifier
            armLift[modifier] = now
        }
    }

    /**
     * Press every active modifier that is not already down on the PC
     * (finger-held ones are not re-pressed) together with the key being
     * committed, and return the set that formed the combination (empty when
     * nothing is active — the caller then sends the key plain). The caller
     * sends the key itself (letter or special key) next, then
     * [endCombination].
     *
     * All active one-shots are consumed by this key: the pressed set is
     * remembered so [endCombination] can release exactly the modifiers this
     * call pressed. Latches and finger-holds persist after the key.
     */
    fun beginCombination(): Set<Modifier> {
        val combinationMods = active
        if (combinationMods.isEmpty()) return emptySet()
        val toPress = combinationMods.filter { it !in pressed }
        for (modifier in toPress) sendDown(modifier)
        combination = toPress
        return combinationMods
    }

    /**
     * Release exactly the modifiers [beginCombination] pressed, and consume
     * the one-shots that formed the combination. A no-op without a
     * preceding [beginCombination] (or a second call). A one-shot armed
     * *while* the combination was in flight (tapped during the partner key)
     * is not in the pressed set and survives for the next key.
     */
    fun endCombination() {
        val toRelease = combination ?: return
        combination = null
        for (modifier in toRelease) {
            sendUp(modifier)
        }
        armed.removeAll(toRelease)
        for (modifier in toRelease) {
            if (modifier !in latched && modifier !in pressed) {
                armLift.remove(modifier)
            }
        }
    }

    /**
     * Leaving the Keyboard screen (mode switch or Back, Q37): clear one-shot
     * arming; preserve latches (visibly latched on return, inert for
     * Touchpad input). Nothing more is sent: armed and latched modifiers
     * never pressed anything by themselves.
     */
    fun onLeaveKeyboard() {
        armed.clear()
        armLift.clear()
    }

    /**
     * Release everything exactly once each (disposal, transport change,
     * Session end/reconnect): finger-held modifiers are up on the PC, a
     * shadow press never sent anything, and armed/latched modifiers never
     * pressed anything by themselves — clearing them sends nothing. The
     * agent releases held modifiers on Session end too (SPEC section 8).
     */
    fun releaseAll() {
        for (modifier in pressed) sendUp(modifier)
        pressed.clear()
        shadowPressed.clear()
        armed.clear()
        latched.clear()
        pressStart.clear()
        armLift.clear()
        combination = null
    }

    companion object {
        /**
         * A press shorter than this is a tap; a deliberate hold lasts
         * longer, so only taps can arm or build a double-tap.
         */
        const val TAP_MAX_MS: Long = 300

        /**
         * The double-tap window (OQ7 closed): the Android platform default —
         * a second tap down within this many ms of the first tap's lift
         * latches; after it, the tap is independent (arm then cancel).
         */
        const val DOUBLE_TAP_WINDOW_MS: Long = 300
    }
}

/**
 * FR-09: which committed keyboard edits are key combinations. While a
 * modifier is [active][ModifierKeys.active] (finger-held, armed or latched),
 * ONE committed ASCII letter travels as a letter key press/release pair — a
 * real key press on the PC, so it combines with the modifier(s)
 * (Ctrl+C, Win+D, Ctrl+Alt+T; docs/protocol/pairing.md, "Modifiers and
 * letters (FR-09)"). The [ModifierKeys.beginCombination] /
 * [ModifierKeys.endCombination] pair presses the modifiers around it and
 * consumes the one-shots.
 *
 * Everything else replays through the normal FR-07 text path and leaves
 * armed/latched state untouched (UX-SPEC section 3, Q35): multi-letter or
 * autocorrected insertions, deletions, digits, symbols, non-ASCII and emoji
 * — sending those as key codes would fire a burst of shortcuts instead.
 * Uppercase ASCII is normalised to lowercase: virtual keys carry no case,
 * the held Shift (or the PC layout) supplies it.
 */
object ModifierCombos {
    /** The letter key for [edit] while [active] modifiers apply, if any. */
    fun letterKeyFor(edit: TextEdit, active: Set<Modifier>): Char? {
        if (active.isEmpty() || edit.deleteBefore != 0) return null
        if (edit.text.length != 1) return null
        val letter = edit.text[0].lowercaseChar()
        return letter.takeIf { it in 'a'..'z' }
    }
}
