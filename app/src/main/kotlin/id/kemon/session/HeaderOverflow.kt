package id.kemon.session

/** The header overflow's connection action (issue #22, UX-SPEC section 2). */
enum class HeaderOverflowAction { Connect, Disconnect, PairAgain }

/**
 * UX-SPEC section 2 / A7 / A8 (Q23 as corrected, Q5): the header overflow
 * replacing the Settings gear offers Connect while Disconnected — the
 * explicit action that also retakes a preempted Session — and Disconnect
 * while Connected or Reconnecting. Reachable in both Touchpad and Keyboard
 * modes, including while Reconnecting; Settings sits below it in the menu.
 *
 * Issue #24 (Q21): while Disconnected(revoked) it offers PairAgain
 * instead of plain Connect — a Connect there would start the loop against
 * another entry and silently destroy the Pairing removed surface.
 */
object HeaderOverflow {
    fun actionFor(status: SessionStatus, reason: DisconnectedReason? = null): HeaderOverflowAction =
        when (status) {
            SessionStatus.Disconnected ->
                if (reason == DisconnectedReason.Revoked) {
                    HeaderOverflowAction.PairAgain
                } else {
                    HeaderOverflowAction.Connect
                }
            SessionStatus.Connected, SessionStatus.Reconnecting -> HeaderOverflowAction.Disconnect
        }
}
