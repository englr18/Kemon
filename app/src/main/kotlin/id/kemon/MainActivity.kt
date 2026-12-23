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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import id.kemon.discovery.DiscoveredPc
import id.kemon.pairing.SharedPreferencesPairedDeviceStore
import id.kemon.session.NotificationPermissionPrompt
import id.kemon.session.SessionLaunchPlanner
import id.kemon.session.SessionService
import id.kemon.session.SharedPreferencesSessionSuppression
import id.kemon.ui.devices.DeviceListScreen
import id.kemon.ui.devices.DeviceListViewModel
import id.kemon.ui.devices.ManualConnectionScreen
import id.kemon.ui.pairing.PairingScreen
import id.kemon.ui.settings.SettingsScreen
import id.kemon.ui.theme.KemonTheme
import id.kemon.ui.touchpad.TouchpadScreen

class MainActivity : ComponentActivity() {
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
            SessionService.start(this)
        }

        // UX-SPEC review fix 11: the notification permission is requested at
        // the first Session start only — never on plain app launch — and once
        // ever. Denial does not block the Session; in-app Disconnect stays
        // the stop path (the notification Stop exists only when granted).
        val requestNotifications =
            registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
        if (launchPlan.requestNotificationPermission) {
            NotificationPermissionPrompt.markPrompted(this)
        }

        setContent {
            KemonTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    if (launchPlan.requestNotificationPermission &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.POST_NOTIFICATIONS,
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        LaunchedEffect(Unit) {
                            requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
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
                                screen = Screen.Touchpad
                            },
                            viewModel = deviceListViewModel,
                        )

                        Screen.Manual -> {
                            BackHandler { screen = Screen.Devices }
                            ManualConnectionScreen(
                                onBack = { screen = Screen.Devices },
                                onConnect = { pc ->
                                    deviceListViewModel.upsertManual(pc)
                                    screen = Screen.Pairing(pc.host, pc.port)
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
                                    SessionService.connect(this@MainActivity)
                                    screen = Screen.Touchpad
                                },
                            )
                        }

                        Screen.Touchpad -> {
                            BackHandler { screen = Screen.Devices }
                            TouchpadScreen(
                                onBack = { screen = Screen.Devices },
                                onOpenSettings = { screen = Screen.Settings(returnToTouchpad = true) },
                            )
                        }

                        is Screen.Settings -> {
                            val back = {
                                screen = if (current.returnToTouchpad) Screen.Touchpad else Screen.Devices
                            }
                            BackHandler(onBack = back)
                            SettingsScreen(onBack = back)
                        }
                    }
                }
            }
        }
    }
}
