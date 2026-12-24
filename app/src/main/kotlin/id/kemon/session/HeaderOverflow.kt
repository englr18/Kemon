package id.kemon.session

/** The header overflow's connection action (issue #22, UX-SPEC section 2). */
enum class HeaderOverflowAction { Connect, Disconnect }

/**
 * UX-SPEC section 2 / A7 / A8 (Q23 as corrected, Q5): the header overflow
 * replacing the Settings gear offers Connect while Disconnected — the
 * explicit action that also retakes a preempted Session — and Disconnect
 * while Connected or Reconnecting. Reachable in both Touchpad and Keyboard
 * modes, including while Reconnecting; Settings sits below it in the menu.
 */
object HeaderOverflow {
    fun actionFor(status: SessionStatus): HeaderOverflowAction = when (status) {
        SessionStatus.Disconnected -> HeaderOverflowAction.Connect
        SessionStatus.Connected, SessionStatus.Reconnecting -> HeaderOverflowAction.Disconnect
    }
}
