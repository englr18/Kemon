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
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import id.kemon.discovery.DiscoveredPc
import id.kemon.pairing.SharedPreferencesPairedDeviceStore
import id.kemon.session.SessionService
import id.kemon.ui.devices.DeviceListScreen
import id.kemon.ui.devices.DeviceListViewModel
import id.kemon.ui.devices.ManualConnectionScreen
import id.kemon.ui.pairing.PairingScreen
import id.kemon.ui.settings.SettingsScreen
import id.kemon.ui.theme.KemonTheme
import id.kemon.ui.touchpad.TouchpadScreen

/** The screen stack; a manual entry and a discovered row end in the same Pairing flow. */
private sealed interface Screen {
    data object Devices : Screen
    data object Manual : Screen
    data class Pairing(val host: String, val port: Int) : Screen
    data object Touchpad : Screen
    data class Settings(val returnToTouchpad: Boolean = false) : Screen
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // FR-04: reconnect to the last-used Paired PC within the app-open
        // budget. The foreground service owns the loop and its notification;
        // with no Paired Device there is nothing to reconnect to.
        val pairedStore = SharedPreferencesPairedDeviceStore(this)
        if (pairedStore.all().isNotEmpty()) {
            SessionService.start(this)
        }

        // FR-04: the Session's notification needs POST_NOTIFICATIONS on 33+.
        val requestNotifications =
            registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

        setContent {
            KemonTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.POST_NOTIFICATIONS,
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        LaunchedEffect(Unit) {
                            requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }

                    var screen by remember { mutableStateOf<Screen>(Screen.Devices) }
                    val deviceListViewModel: DeviceListViewModel = viewModel()

                    when (val current = screen) {
                        Screen.Devices -> DeviceListScreen(
                            onPair = { pc: DiscoveredPc ->
                                screen = Screen.Pairing(pc.host, pc.port)
                            },
                            onAddManual = { screen = Screen.Manual },
                            onOpenTouchpad = { screen = Screen.Touchpad },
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
