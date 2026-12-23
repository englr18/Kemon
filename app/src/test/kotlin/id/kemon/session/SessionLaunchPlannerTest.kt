package id.kemon.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * UX-SPEC section 1 (Q1), section 2 (Q3) and review fix 11: the pure launch
 * decision. While suppressed (explicit Disconnect/Stop, preemption, or
 * revocation) nothing auto-starts; the notification permission is asked at
 * the first Session start only, never on plain app launch.
 */
class SessionLaunchPlannerTest {

    @Test
    fun `a paired device without suppression auto-opens the touchpad`() {
        val plan = SessionLaunchPlanner.plan(
            hasPairedDevice = true,
            isExplicitlyDisconnected = false,
            notificationPermissionPromptedBefore = true,
        )
        assertEquals(SessionLaunchPlanner.LaunchScreen.Touchpad, plan.screen)
        assertTrue(plan.startSessionService)
        assertFalse(plan.requestNotificationPermission)
    }

    @Test
    fun `suppression keeps launch on Devices and starts no session`() {
        val plan = SessionLaunchPlanner.plan(
            hasPairedDevice = true,
            isExplicitlyDisconnected = true,
            notificationPermissionPromptedBefore = true,
        )
        assertEquals(SessionLaunchPlanner.LaunchScreen.Devices, plan.screen)
        assertFalse(plan.startSessionService)
        assertFalse(plan.requestNotificationPermission)
    }

    @Test
    fun `no paired device lands on Devices with no session`() {
        val plan = SessionLaunchPlanner.plan(
            hasPairedDevice = false,
            isExplicitlyDisconnected = false,
            notificationPermissionPromptedBefore = true,
        )
        assertEquals(SessionLaunchPlanner.LaunchScreen.Devices, plan.screen)
        assertFalse(plan.startSessionService)
        assertFalse(plan.requestNotificationPermission)
    }

    @Test
    fun `the notification permission is requested at the first session start only`() {
        val firstStart = SessionLaunchPlanner.plan(
            hasPairedDevice = true,
            isExplicitlyDisconnected = false,
            notificationPermissionPromptedBefore = false,
        )
        assertTrue(firstStart.startSessionService)
        assertTrue(firstStart.requestNotificationPermission)

        // A later start (denial recorded) never re-prompts.
        val later = SessionLaunchPlanner.plan(
            hasPairedDevice = true,
            isExplicitlyDisconnected = false,
            notificationPermissionPromptedBefore = true,
        )
        assertFalse(later.requestNotificationPermission)
    }

    @Test
    fun `a suppressed first launch asks for nothing`() {
        val plan = SessionLaunchPlanner.plan(
            hasPairedDevice = true,
            isExplicitlyDisconnected = true,
            notificationPermissionPromptedBefore = false,
        )
        assertFalse(plan.requestNotificationPermission)
    }
}
