package id.kemon.session

/**
 * The pure launch decision (UX-SPEC section 1 Q1, section 2 Q3, review fix 11):
 *
 * - A last-used Paired Device with no explicit Disconnect/preemption/
 *   revocation suppression auto-opens the Touchpad (Reconnecting until
 *   Connected) and starts the Session service; otherwise launch lands on
 *   Devices and no Session runs.
 * - The POST_NOTIFICATIONS permission is requested at the first Session
 *   start only — never on plain app launch — and only once ever; denial
 *   does not block the Session.
 */
object SessionLaunchPlanner {

    enum class LaunchScreen { Devices, Touchpad }

    data class Plan(
        val screen: LaunchScreen,
        val startSessionService: Boolean,
        val requestNotificationPermission: Boolean,
    )

    fun plan(
        hasPairedDevice: Boolean,
        isExplicitlyDisconnected: Boolean,
        notificationPermissionPromptedBefore: Boolean,
    ): Plan {
        val connectable = hasPairedDevice && !isExplicitlyDisconnected
        return Plan(
            screen = if (connectable) LaunchScreen.Touchpad else LaunchScreen.Devices,
            startSessionService = connectable,
            requestNotificationPermission = connectable && !notificationPermissionPromptedBefore,
        )
    }
}
