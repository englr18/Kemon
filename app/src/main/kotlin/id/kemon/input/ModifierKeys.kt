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

    /** Finger-held (momentary): the modifier applies until the finger lifts. */
    Pressed,
}

/**
 * FR-09 / UX-SPEC section 3 (Q7/Q35/Q36/Q37, review fix 6): the modifier
 * state model — pure decision logic, wired to pointers by the keyboard UI:
 *
 * - **Finger-held (momentary):** touch-down on a released modifier makes it
 *   apply until lift. A *tap* (quick lift) sends no press at all — it arms
 *   instead — so a quick Win tap never opens Start; a deliberate long hold
 *   is a real press+release pair, and a long-held Win alone may open Start
 *   on lift, exactly like a physical key.
 * - **One-shot (armed):** a single tap arms the modifier. **Nothing is
 *   sent by arming itself** — the press goes out only together with the
 *   next committed ASCII letter or panel special key
 *   ([beginCombination] / [endCombination]) and is released right after
 *   that key. Tapping the armed modifier again after the 300 ms
 *   double-tap window cancels the arming (AC6).
 * - **Latched:** a double-tap (second tap down within 300 ms of the first
 *   tap's lift, and lifted quickly) latches the modifier — nothing is
 *   sent for the latch itself, so double-tapping Win never opens Start.
 *   Each following key is pressed with the modifier down; tapping the
 *   latched modifier unlatches it (again, nothing sent).
 *
 * Several modifiers may be active at once (Ctrl+Alt+T): a combination
 * presses all of them together with the key and consumes all active
 * one-shots; latches and finger-holds persist.
 *
 * [onLeaveKeyboard] (mode switch or Back) clears one-shot arming and
 * preserves latches (visibly latched on return, inert for Touchpad input);
 * [releaseAll] (Session end/reconnect) clears everything and releases only
 * the modifiers actually down on the PC.
 */
class ModifierKeys(
    private val sendDown: (Modifier) -> Unit,
    private val sendUp: (Modifier) -> Unit,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    /**
     * How the touch currently on a modifier began — decided at touch-down
     * from the modifier's state then, resolved at lift (see [onUp]).
     */
    private enum class TouchOrigin {
        /** Touch on a released modifier: quick lift arms, long hold is momentary. */

        FreshPress,

        /**
         * Touch on an armed modifier inside the double-tap window: quick
         * lift latches; a long hold cancels the arming. Never sends a lone
         * press by itself either way (a combination committing *during*
         * the touch still presses it via [beginCombination]).
         */
        SecondTap,

        /**
         * Touch on an armed modifier after the window: the arming is
         * cancelled at touch-down (AC6); this touch is consumed — a quick
         * lift does not re-arm. A long hold is a deliberate momentary press.
         */
        CancellingTap,

        /** Touch on a latched modifier: the latch is removed at touch-down; the touch itself is a no-op. */
        UnlatchTap,
    }

    /** One-shot armed by a single tap: nothing sent until its key commits. */
    private val armed = mutableSetOf<Modifier>()

    /** Latched by a double-tap: nothing sent until each following key commits. */
    private val latched = mutableSetOf<Modifier>()

    /** Fingers down right now, by how each touch began. */
    private val touches = mutableMapOf<Modifier, TouchOrigin>()

    /** When each current touch went down (tap-duration decisions). */
    private val touchStart = mutableMapOf<Modifier, Long>()

    /**
     * When each armed modifier's arming tap lifted. The double-tap window
     * (second tap down within this + [DOUBLE_TAP_WINDOW_MS]) turns an armed
     * modifier latched on its quick lift; a tap down after it cancels
     * instead (AC6).
     */
    private val armLift = mutableMapOf<Modifier, Long>()

    /**
     * Modifiers actually down on the PC right now. A press is emitted
     * lazily — only when a key combination commits while the modifier is
     * active, or when a deliberate long hold lifts (a lone press pair) —
     * never for a tap.
     */
    private val downOnPc = mutableSetOf<Modifier>()

    /**
     * The combination currently being sent ([beginCombination] /
     * [endCombination] bracket): which modifiers it pressed (to release) and
     * which one-shots it must consume, or null when none is in flight.
     */
    private var combinationPressed: List<Modifier>? = null
    private var combinationOneShots: Set<Modifier> = emptySet()

    /**
     * Modifiers that apply to the next key: finger-held, armed or latched.
     * An unlatch touch is excluded — it just removed its latch.
     */
    val active: Set<Modifier>
        get() = armed + latched + touches.filterValues { it != TouchOrigin.UnlatchTap }.keys

    /** The visible [ModifierState] of [modifier] (Pressed outranks the rest). */
    fun stateOf(modifier: Modifier): ModifierState = when {
        modifier in touches -> ModifierState.Pressed
        modifier in latched -> ModifierState.Latched
        modifier in armed -> ModifierState.Armed
        else -> ModifierState.None
    }

    /**
     * Touch-down. The touch's origin is decided here from the modifier's
     * current state; nothing is sent to the PC yet (a press goes out only
     * with a committing key, or at the lift of a deliberate long hold):
     *
     * - Latched: unlatch immediately — this touch is a no-op.
     * - Armed, down within [DOUBLE_TAP_WINDOW_MS] of the arming lift:
     *   second half of a double-tap (arming kept until the lift decides).
     * - Armed, down after the window: cancel the arming now (AC6); this
     *   touch is consumed and does not re-arm on a quick lift.
     * - Released: a fresh touch — a quick lift will arm it.
     */
    fun onDown(modifier: Modifier) {
        if (modifier in touches) return // Second finger: already being touched.
        val now = nowMs()
        touchStart[modifier] = now
        when {
            latched.remove(modifier) -> {
                armLift.remove(modifier)
                touches[modifier] = TouchOrigin.UnlatchTap
            }

            modifier in armed -> {
                val liftedAt = armLift[modifier]
                if (liftedAt == null || now - liftedAt > DOUBLE_TAP_WINDOW_MS) {
                    armed.remove(modifier)
                    armLift.remove(modifier)
                    touches[modifier] = TouchOrigin.CancellingTap
                } else {
                    touches[modifier] = TouchOrigin.SecondTap
                }
            }

            else -> touches[modifier] = TouchOrigin.FreshPress
        }
    }

    /**
     * Lift: resolve the touch by its [TouchOrigin] and duration. A quick
     * touch (< [TAP_MAX_MS]) is a tap; a long touch is a deliberate hold.
     *
     * - Fresh press: quick → arm (nothing sent — unless a combination
     *   already pressed it during the touch, in which case just release
     *   and do not arm); long → a real press+release pair (a lone pair
     *   only if no combination already pressed it).
     * - Second tap: quick → latch (disarm); long → disarm. Never a lone
     *   press: a failed double-tap must not open Start either.
     * - Cancelling tap: arming already cancelled at touch-down; quick →
     *   nothing; long → release (or the lone pair if never pressed).
     * - Unlatch tap: nothing (the latch left at touch-down).
     */
    fun onUp(modifier: Modifier) {
        val origin = touches.remove(modifier) ?: return
        val downAt = touchStart.remove(modifier) ?: return
        val now = nowMs()
        val quick = now - downAt <= TAP_MAX_MS
        val pressedForCombination = modifier in downOnPc
        when (origin) {
            TouchOrigin.FreshPress -> {
                if (quick) {
                    if (pressedForCombination) {
                        releaseFromPc(modifier)
                    } else {
                        armed += modifier
                        armLift[modifier] = now
                    }
                } else {
                    releaseFromPcOrPair(modifier)
                }
            }

            TouchOrigin.SecondTap -> {
                armed.remove(modifier)
                armLift.remove(modifier)
                if (quick) latched += modifier
                if (pressedForCombination) releaseFromPc(modifier)
            }

            TouchOrigin.CancellingTap -> {
                if (!quick) releaseFromPcOrPair(modifier)
                else if (pressedForCombination) releaseFromPc(modifier)
            }

            TouchOrigin.UnlatchTap -> {
                if (pressedForCombination) releaseFromPc(modifier)
            }
        }
    }

    /**
     * Press every active modifier that is not already down on the PC
     * together with the key being committed, and return the set that formed
     * the combination (empty when nothing is active — the caller then sends
     * the key plain). The caller sends the key itself (letter or special
     * key) next, then [endCombination].
     *
     * All one-shots armed at this moment are consumed by this key: the set
     * is remembered so [endCombination] can consume exactly those. Latches
     * and finger-holds persist after the key.
     */
    fun beginCombination(): Set<Modifier> {
        val combinationMods = active
        if (combinationMods.isEmpty()) return emptySet()
        val toPress = combinationMods.filter { it !in downOnPc }
        for (modifier in toPress) {
            sendDown(modifier)
            downOnPc += modifier
        }
        combinationPressed = toPress
        combinationOneShots = armed.intersect(combinationMods)
        return combinationMods
    }

    /**
     * Release exactly the modifiers [beginCombination] pressed that are no
     * longer finger-held, and consume the one-shots that formed the
     * combination. A no-op without a preceding [beginCombination] (or a
     * second call). A one-shot armed *while* the combination was in flight
     * (tapped during the partner key) is not consumed and survives.
     */
    fun endCombination() {
        val toRelease = combinationPressed ?: return
        combinationPressed = null
        for (modifier in toRelease) {
            if (modifier !in touches) releaseFromPc(modifier)
        }
        for (modifier in combinationOneShots) {
            if (modifier !in touches) {
                armed.remove(modifier)
                armLift.remove(modifier)
            }
        }
        combinationOneShots = emptySet()
    }

    /**
     * Leaving the Keyboard screen (mode switch or Back, Q37): clear one-shot
     * arming; preserve latches (visibly latched on return, inert for
     * Touchpad input). Nothing was sent for armed/latched modifiers, so
     * leaving sends nothing either.
     */
    fun onLeaveKeyboard() {
        armed.clear()
        armLift.clear()
    }

    /**
     * Session end/reconnect: clear everything (Q5). Modifiers actually down
     * on the PC are released; a touch still in flight sends nothing more
     * (its lift becomes a no-op — [onUp] finds no touch). The agent
     * releases held modifiers on Session end too (SPEC section 8).
     */
    fun releaseAll() {
        for (modifier in downOnPc) sendUp(modifier)
        downOnPc.clear()
        armed.clear()
        latched.clear()
        touches.clear()
        touchStart.clear()
        armLift.clear()
        combinationPressed = null
        combinationOneShots = emptySet()
    }

    /** Release [modifier] if it is down on the PC. */
    private fun releaseFromPc(modifier: Modifier) {
        if (downOnPc.remove(modifier)) sendUp(modifier)
    }

    /**
     * The lift of a deliberate long hold: release if a combination already
     * pressed it, else emit the lone press+release pair a physical hold
     * would produce (a held Win alone may open Start on lift, §3).
     */
    private fun releaseFromPcOrPair(modifier: Modifier) {
        if (downOnPc.remove(modifier)) {
            sendUp(modifier)
        } else {
            sendDown(modifier)
            sendUp(modifier)
        }
    }

    companion object {
        /**
         * A touch shorter than this is a tap; a deliberate hold lasts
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
