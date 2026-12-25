package id.kemon

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import id.kemon.connection.ManualAddressProbe
import id.kemon.connection.ManualDestination
import id.kemon.connection.ManualDestinationRouter
import id.kemon.discovery.DiscoveredPc
import id.kemon.input.Modifier as KeyboardModifier
import id.kemon.input.ModifierKeys
import id.kemon.input.ModifierState
import id.kemon.onboarding.OnboardingPlanner
import id.kemon.onboarding.OnboardingStore
import id.kemon.pairing.SharedPreferencesPairedDeviceStore
import id.kemon.pairing.idHexString
import id.kemon.session.NotificationPermissionPrompt
import id.kemon.session.RevokedPairingRoute
import id.kemon.session.SessionLaunchPlanner
import id.kemon.session.SessionService
import id.kemon.session.SharedPreferencesSessionSuppression
import id.kemon.ui.devices.DeviceListScreen
import id.kemon.ui.devices.DeviceListViewModel
import id.kemon.ui.devices.ManualConnectionScreen
import id.kemon.ui.devices.PcDetailsScreen
import id.kemon.ui.onboarding.OnboardingScreen
import id.kemon.ui.pairing.PairingScreen
import id.kemon.ui.settings.SettingsScreen
import id.kemon.ui.theme.KemonTheme
import id.kemon.ui.touchpad.TouchpadScreen

/**
 * Issue #24 (Q21): Pair again enters the Pairing flow for that PC; the
 * entry stays deleted. Via-discovery (no cached address) lands on Devices
 * where the PC appears in Discovered and its row starts Pairing.
 */
private fun pairAgain(route: RevokedPairingRoute, navigate: (Screen) -> Unit) {
    SessionService.consumeRevokedPairingRoute()
    when (route) {
        is RevokedPairingRoute.Direct -> navigate(Screen.Pairing(route.host, route.port, route.pcName))
        RevokedPairingRoute.PairAgainViaDiscovery -> navigate(Screen.Devices)
    }
}

class MainActivity : ComponentActivity() {
    /**
     * UX-SPEC review fix 11: the POST_NOTIFICATIONS permission is requested
     * at the first Session start only — never on plain app launch — and once
     * ever. [startSession] is the single funnel every Session start goes
     * through (launch auto-open, pairing success, Paired-row tap, Devices-card
     * Connect), so the first-ever start prompts here and records it in the
     * result callback; denial does not block the Session, and in-app
     * Disconnect stays the stop path.
     */
    private var requestNotifications: androidx.activity.result.ActivityResultLauncher<String>? =
        null

    private fun startSession() {
        SessionService.start(this)
        promptNotificationsOnce()
    }

    private fun promptNotificationsOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (NotificationPermissionPrompt.hasBeenPrompted(this)) return
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        requestNotifications?.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // UX-SPEC section 1 (Q1) + section 2 (Q3/Q4): launch auto-opens the
        // Touchpad for the last-used Paired Device unless the Session was
        // explicitly disconnected (or preempted/revoked — same flag), showing
        // Reconnecting until Connected; otherwise it lands on Devices.
        val pairedStore = SharedPreferencesPairedDeviceStore(this)
        val suppression = SharedPreferencesSessionSuppression(this)
        val hasPairedDevice = pairedStore.all().isNotEmpty()
        val launchPlan = SessionLaunchPlanner.plan(
            hasPairedDevice = hasPairedDevice,
            isExplicitlyDisconnected = suppression.isExplicitlyDisconnected,
            notificationPermissionPromptedBefore =
                NotificationPermissionPrompt.hasBeenPrompted(this),
        )
        // Issue #26 (UX-SPEC A1, Q25, review fix 3): first launch shows A1
        // onboarding before Devices only when onboarding was never completed
        // or skipped AND no Paired Device exists; an update over a paired
        // install never sees it. A restored saved screen (rotation/process
        // death mid-onboarding) is re-gated by the same decision below, so
        // a completed user never lands back on A1 from a stale bundle.
        val onboardingCompleted = OnboardingStore.isCompleted(this)
        val showOnboarding = OnboardingPlanner.shouldShow(
            onboardingCompleted = onboardingCompleted,
            hasPairedDevice = hasPairedDevice,
        )
        if (launchPlan.startSessionService) {
            startSession()
        }

        requestNotifications =
            registerForActivityResult(ActivityResultContracts.RequestPermission()) {
                NotificationPermissionPrompt.markPrompted(this)
            }

        setContent {
            KemonTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    // UX-SPEC review fix 11 (second half): a process death
                    // between the launch start and the composition must not
                    // lose the first-Session-start prompt — fire it once the
                    // UI is up (the launcher callback records it).
                    if (launchPlan.requestNotificationPermission) {
                        LaunchedEffect(Unit) { promptNotificationsOnce() }
                    }

                    // UX-SPEC section 1 (Q1): rotation/process death restores
                    // the current screen instead of resetting to Devices. A
                    // fresh launch starts on the planner's screen.
                    val initialScreen = when {
                        showOnboarding -> Screen.Onboarding()
                        launchPlan.screen == SessionLaunchPlanner.LaunchScreen.Touchpad -> Screen.Touchpad
                        else -> Screen.Devices
                    }
                    var screen by rememberSaveable(
                        stateSaver = ScreenSaver.Saver,
                        init = { mutableStateOf(initialScreen) },
                    )
                    // Issue #26 review (c): a restored Onboarding screen is
                    // re-gated — completed/skipped (or now paired) falls back
                    // to Devices instead of reshowing A1 from a stale bundle.
                    screen = OnboardingPlanner.restoreOrFallback(
                        restored = screen,
                        onboardingCompleted = onboardingCompleted,
                        hasPairedDevice = hasPairedDevice,
                    )
                    // Issue #22 (UX-SPEC section 4.1, Q23 as corrected):
                    // keyboard mode is hoisted beside the screen stack so
                    // Settings Back (overflow → Settings → Back) returns to
                    // the originating mode instead of resetting to Touchpad.
                    // Saved at this level: rotation/process death on either
                    // screen restores the mode (Q1).
                    var keyboardMode by rememberSaveable { mutableStateOf(false) }
                    // Issue #23 (Q13): a terminal pairing failure returns to
                    // Devices with the reason; hoisted beside the screen
                    // stack so it survives the Pairing → Devices switch.
                    var pairingFailure by rememberSaveable { mutableStateOf<String?>(null) }
                    val deviceListViewModel: DeviceListViewModel = viewModel()

                    // FR-09 / UX-SPEC section 3 (issue #20, Q37): the modifier
                    // state is owned here, above the screen switch — leaving
                    // Keyboard by mode switch or Back clears one-shot arming
                    // but preserves latches (visibly latched on return, inert
                    // for Touchpad input), which a screen-local state would
                    // lose on unmount. Fresh state per transport: a new
                    // Session starts with nothing held or armed, and Session
                    // end/reconnect clears everything (SPEC section 8, Q5).
                    val modifierTransport by SessionService.input.collectAsState()
                    val modifierKeys = remember(modifierTransport) {
                        ModifierKeys(
                            sendDown = { modifier -> modifierTransport?.modifier(modifier, down = true) },
                            sendUp = { modifier -> modifierTransport?.modifier(modifier, down = false) },
                        )
                    }
                    var modifierStates by remember(modifierTransport) {
                        mutableStateOf(KeyboardModifier.entries.associateWith { ModifierState.None })
                    }
                    val refreshModifiers = {
                        modifierStates = KeyboardModifier.entries.associateWith {
                            modifierKeys.stateOf(it)
                        }
                    }
                    DisposableEffect(modifierKeys) {
                        onDispose {
                            // Leaving the keyboard (Back to Devices, a
                            // transport swap): everything off. The agent
                            // releases held modifiers on Session end too
                            // (SPEC section 8) — this side must not disagree.
                            modifierKeys.releaseAll()
                        }
                    }

                    when (val current = screen) {
                        is Screen.Onboarding -> {
                            // Issue #26 (UX-SPEC A1): Skip at any step,
                            // system Back, and completion all persist the
                            // done flag and exit to Devices ("exit is Devices
                            // from any step"); the step itself rides
                            // ScreenSaver so rotation/process death restores
                            // it (Q25).
                            val exitToDevices = {
                                OnboardingStore.markCompleted(this@MainActivity)
                                screen = Screen.Devices
                            }
                            BackHandler(onBack = exitToDevices)
                            OnboardingScreen(
                                step = current.step,
                                onStepChange = { next -> screen = Screen.Onboarding(next) },
                                onExitToDevices = exitToDevices,
                            )
                        }

                        Screen.Devices -> DeviceListScreen(
                            pairingFailureMessage = pairingFailure,
                            onDismissPairingFailure = { pairingFailure = null },
                            onPair = { pc: DiscoveredPc ->
                                pairingFailure = null
                                screen = Screen.Pairing(pc.host, pc.port, pc.name)
                            },
                            onAddManual = { screen = Screen.Manual },
                            onOpenTouchpad = { device ->
                                // UX-SPEC section 2 (Q23): a Paired-row tap is
                                // an explicit Connect for THAT PC — it clears
                                // suppression and targets the tapped device.
                                SessionService.startForDevice(this@MainActivity, device)
                                promptNotificationsOnce()
                                screen = Screen.Touchpad
                            },
                            onSessionConnect = { promptNotificationsOnce() },
                            onPairAgain = { route -> pairAgain(route) { screen = it } },
                            onOpenPcDetails = { device ->
                                screen = Screen.PcDetails(device.deviceId.idHexString())
                            },
                            viewModel = deviceListViewModel,
                        )

                        Screen.Manual -> {
                            BackHandler { screen = Screen.Devices }
                            ManualConnectionScreen(
                                onBack = { screen = Screen.Devices },
                                probe = { pc -> ManualAddressProbe.isReachable(pc) },
                                onConnect = { pc ->
                                    deviceListViewModel.upsertManual(pc)
                                    // UX-SPEC A3 (Q12/Q16): an already-paired
                                    // PC goes to Touchpad (explicit Connect
                                    // for that device); an unpaired one goes
                                    // to Pairing.
                                    val pairedDevices = pairedStore.all()
                                    when (ManualDestinationRouter.route(pc, pairedDevices)) {
                                        ManualDestination.Touchpad -> {
                                            pairedDevices.firstOrNull {
                                                it.host == pc.host && it.port == pc.port
                                            }?.let { device ->
                                                SessionService.startForDevice(
                                                    this@MainActivity,
                                                    device,
                                                )
                                            } ?: SessionService.connect(this@MainActivity)
                                            promptNotificationsOnce()
                                            screen = Screen.Touchpad
                                        }
                                        ManualDestination.Pairing ->
                                            screen = Screen.Pairing(pc.host, pc.port)
                                    }
                                },
                            )
                        }

                        is Screen.Pairing -> {
                            // PairingScreen owns its BackHandler (cancel +
                            // leave, issue #23 Q13); no second handler here.
                            PairingScreen(
                                host = current.host,
                                port = current.port,
                                pcName = current.pcName,
                                onBack = { screen = Screen.Devices },
                                onFailed = { reason ->
                                    pairingFailure = reason
                                    screen = Screen.Devices
                                },
                                onPaired = {
                                    // Pairing success advances to the Touchpad
                                    // (UX-SPEC section 5) as an explicit Connect.
                                    // On a fresh install this IS the first
                                    // Session start — prompt here (review fix 11).
                                    SessionService.connect(this@MainActivity)
                                    promptNotificationsOnce()
                                    screen = Screen.Touchpad
                                },
                            )
                        }

                        Screen.Touchpad -> {
                            BackHandler {
                                // Q37: Back leaves the Keyboard — arming
                                // cleared, latches preserved (inert for
                                // Touchpad input, live again on return).
                                modifierKeys.onLeaveKeyboard()
                                refreshModifiers()
                                screen = Screen.Devices
                            }
                            TouchpadScreen(
                                onBack = {
                                    modifierKeys.onLeaveKeyboard()
                                    refreshModifiers()
                                    screen = Screen.Devices
                                },
                                onOpenSettings = {
                                    // Q37: leaving Keyboard for Settings clears
                                    // one-shot arming (latches persist); returning
                                    // to Keyboard must not resurrect an armed
                                    // modifier across the round trip.
                                    if (keyboardMode) {
                                        modifierKeys.onLeaveKeyboard()
                                        refreshModifiers()
                                    }
                                    screen = Screen.Settings(returnToKeyboard = keyboardMode)
                                },
                                onExplicitConnect = {
                                    // Issue #22 (UX-SPEC section 2, review fix 1):
                                    // the overflow Connect is an explicit Connect —
                                    // clears suppression (incl. preemption) via the
                                    // state ticket's service API and never auto-retakes.
                                    SessionService.connect(this@MainActivity)
                                    promptNotificationsOnce()
                                },
                                onExplicitDisconnect = {
                                    // Issue #22 (Q4/Q23 as corrected): the overflow
                                    // Disconnect has identical semantics to the
                                    // notification Stop via the state ticket's API.
                                    SessionService.disconnect(this@MainActivity)
                                },
                                onPairAgain = { route -> pairAgain(route) { screen = it } },
                                keyboardMode = keyboardMode,
                                onKeyboardModeChange = { keyboardMode = it },
                                modifierKeys = modifierKeys,
                                modifierStates = modifierStates,
                                onModifiersChanged = refreshModifiers,
                            )
                        }

                        is Screen.Settings -> {
                            // Issue #22 (UX-SPEC section 4.1): Back returns to
                            // the mode Settings was entered from — Keyboard
                            // mode is restored from the hoisted saved state,
                            // so IME/panels resume as they were left (Q39).
                            val back = {
                                keyboardMode = current.returnToKeyboard
                                screen = Screen.Touchpad
                            }
                            BackHandler(onBack = back)
                            SettingsScreen(onBack = back)
                        }

                        is Screen.PcDetails -> {
                            BackHandler { screen = Screen.Devices }
                            PcDetailsScreen(
                                deviceIdHex = current.deviceIdHex,
                                onBack = { screen = Screen.Devices },
                                onRemoved = { screen = Screen.Devices },
                            )
                        }
                    }
                }
            }
        }
    }
}
