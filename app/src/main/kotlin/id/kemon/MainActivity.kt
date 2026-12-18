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
import id.kemon.discovery.DiscoveredPc
import id.kemon.ui.devices.DeviceListScreen
import id.kemon.ui.pairing.PairingScreen
import id.kemon.ui.theme.KemonTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // FR-01 lists discovered PCs; FR-03 pairs with one from an explicit tap.
        // Input injection, settings and telemetry are not implemented yet.
        setContent {
            KemonTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    var pairingTarget by remember {
                        mutableStateOf<Pair<String, Int>?>(null)
                    }
                    val target = pairingTarget
                    if (target == null) {
                        DeviceListScreen(onPair = { pc: DiscoveredPc ->
                            pairingTarget = pc.host to pc.port
                        })
                    } else {
                        BackHandler { pairingTarget = null }
                        PairingScreen(
                            host = target.first,
                            port = target.second,
                            onBack = { pairingTarget = null },
                        )
                    }
                }
            }
        }
    }
}
