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
import id.kemon.connection.ManualTarget
import id.kemon.connection.ManualTargetRouter
import id.kemon.discovery.DiscoveredPc
import id.kemon.input.Modifier as KeyboardModifier
import id.kemon.input.ModifierKeys
import id.kemon.input.ModifierState
import id.kemon.pairing.SharedPreferencesPairedDeviceStore
import id.kemon.pairing.idHexString
import id.kemon.session.NotificationPermissionPrompt
import id.kemon.session.SessionLaunchPlanner
import id.kemon.session.SessionService
import id.kemon.session.SharedPreferencesSessionSuppression
import id.kemon.ui.devices.DeviceListScreen
import id.kemon.ui.devices.DeviceListViewModel
import id.kemon.ui.devices.ManualConnectionScreen
import id.kemon.ui.devices.PcDetailsScreen
import id.kemon.ui.pairing.PairingScreen
import id.kemon.ui.settings.SettingsScreen
import id.kemon.ui.theme.KemonTheme
import id.kemon.ui.touchpad.TouchpadScreen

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
        val launchPlan = SessionLaunchPlanner.plan(
            hasPairedDevice = pairedStore.all().isNotEmpty(),
            isExplicitlyDisconnected = suppression.isExplicitlyDisconnected,
            notificationPermissionPromptedBefore =
                NotificationPermissionPrompt.hasBeenPrompted(this),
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
                    val initialScreen = if (launchPlan.screen == SessionLaunchPlanner.LaunchScreen.Touchpad) {
                        Screen.Touchpad
                    } else {
                        Screen.Devices
                    }
                    var screen by rememberSaveable(
                        stateSaver = ScreenSaver.Saver,
                        init = { mutableStateOf(initialScreen) },
                    )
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
                        Screen.Devices -> DeviceListScreen(
                            onPair = { pc: DiscoveredPc ->
                                screen = Screen.Pairing(pc.host, pc.port)
                            },
                            onAddManual = { screen = Screen.Manual },
                            onOpenTouchpad = {
                                // UX-SPEC section 2 (Q23): a Paired-row tap is
                                // an explicit Connect — it clears suppression.
                                SessionService.connect(this@MainActivity)
                                promptNotificationsOnce()
                                screen = Screen.Touchpad
                            },
                            onSessionConnect = { promptNotificationsOnce() },
                            onOpenPcDetails = { device ->
                                screen = Screen.PcDetails(device.deviceId.idHexString())
                            },
                            viewModel = deviceListViewModel,
                        )

                        Screen.Manual -> {
                            BackHandler { screen = Screen.Devices }
                            ManualConnectionScreen(
                                onBack = { screen = Screen.Devices },
                                probe = { pc ->
                                    // A3 unreachable guidance (issue #19): a
                                    // plain TCP connect tells us whether
                                    // anything listens at the typed address,
                                    // before any Pairing traffic.
                                    runCatching {
                                        java.net.Socket().use { socket ->
                                            socket.connect(
                                                java.net.InetSocketAddress(pc.host, pc.port),
                                                MANUAL_PROBE_TIMEOUT_MS,
                                            )
                                        }
                                        true
                                    }.getOrDefault(false)
                                },
                                onConnect = { pc ->
                                    deviceListViewModel.upsertManual(pc)
                                    // UX-SPEC A3 (Q12/Q16): an already-paired
                                    // PC goes to Touchpad (explicit Connect);
                                    // an unpaired one goes to Pairing.
                                    when (
                                        val target = ManualTargetRouter.route(
                                            pc,
                                            pairedStore.all(),
                                        )
                                    ) {
                                        is ManualTarget.Touchpad -> {
                                            SessionService.connect(this@MainActivity)
                                            promptNotificationsOnce()
                                            screen = Screen.Touchpad
                                        }
                                        is ManualTarget.Pairing ->
                                            screen = Screen.Pairing(pc.host, pc.port)
                                    }
                                },
                            )
                        }

                        is Screen.Pairing -> {
                            BackHandler { screen = Screen.Devices }
                            PairingScreen(
                                host = current.host,
                                port = current.port,
                                onBack = { screen = Screen.Devices },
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
                                onOpenSettings = { screen = Screen.Settings(returnToTouchpad = true) },
                                modifierKeys = modifierKeys,
                                modifierStates = modifierStates,
                                onModifiersChanged = refreshModifiers,
                            )
                        }

                        is Screen.Settings -> {
                            val back = {
                                screen = if (current.returnToTouchpad) Screen.Touchpad else Screen.Devices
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

    companion object {
        /** A3 reachability probe timeout (issue #19). */
        private const val MANUAL_PROBE_TIMEOUT_MS = 3_000
    }
}
