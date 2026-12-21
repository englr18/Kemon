package id.kemon

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import id.kemon.connection.ManualConnectionTarget
import id.kemon.discovery.DiscoveredPc
import id.kemon.ui.devices.DeviceListScreen
import id.kemon.ui.devices.DeviceListViewModel
import id.kemon.ui.devices.ManualConnectionScreen
import id.kemon.ui.pairing.PairingScreen
import id.kemon.ui.theme.KemonTheme

/** The screen stack; a manual entry and a discovered row end in the same Pairing flow. */
private sealed interface Screen {
    data object Devices : Screen
    data object Manual : Screen
    data class Pairing(val target: ManualConnectionTarget) : Screen
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // FR-01 lists discovered PCs; FR-02 adds manual IP:port entry for when
        // mDNS is blocked; FR-03 pairs with one from an explicit tap. Manual
        // and discovered rows share the same Pairing screen. Input injection,
        // settings and telemetry are not implemented yet.
        setContent {
            KemonTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    var screen by remember { mutableStateOf<Screen>(Screen.Devices) }
                    val deviceListViewModel: DeviceListViewModel = viewModel()

                    when (val current = screen) {
                        Screen.Devices -> DeviceListScreen(
                            onPair = { pc: DiscoveredPc ->
                                screen = Screen.Pairing(ManualConnectionTarget(pc.host, pc.port))
                            },
                            onAddManual = { screen = Screen.Manual },
                            viewModel = deviceListViewModel,
                        )

                        Screen.Manual -> {
                            BackHandler { screen = Screen.Devices }
                            ManualConnectionScreen(
                                onBack = { screen = Screen.Devices },
                                onConnect = { target ->
                                    deviceListViewModel.upsertManual(target)
                                    screen = Screen.Pairing(target)
                                },
                            )
                        }

                        is Screen.Pairing -> {
                            BackHandler { screen = Screen.Devices }
                            PairingScreen(
                                host = current.target.host,
                                port = current.target.port,
                                onBack = { screen = Screen.Devices },
                            )
                        }
                    }
                }
            }
        }
    }
}