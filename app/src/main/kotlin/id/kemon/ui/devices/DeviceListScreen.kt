package id.kemon.ui.devices

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import id.kemon.R
import id.kemon.discovery.DeviceListEntry

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceListScreen(viewModel: DeviceListViewModel = viewModel()) {
    val state by viewModel.state.collectAsState()
    val devices = state.devices()

    Scaffold(
        topBar = {
            TopAppBar(title = { Text(stringResource(R.string.devices_title)) })
        },
    ) { padding ->
        if (devices.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = stringResource(R.string.no_pcs_found),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = stringResource(R.string.no_pcs_hint),
                    style = MaterialTheme.typography.bodyMedium,
                )
                state.discoveryError?.let { message ->
                    Text(
                        text = stringResource(R.string.discovery_error, message),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        } else {
            LazyColumn(modifier = Modifier.padding(padding)) {
                items(items = devices, key = { it.pc.instanceId }) { entry ->
                    DeviceRow(entry)
                }
            }
        }
    }
}

@Composable
private fun DeviceRow(entry: DeviceListEntry) {
    val online = stringResource(
        if (entry.isOnline) R.string.status_online else R.string.status_offline,
    )
    Column {
        ListItem(
            headlineContent = { Text(entry.pc.name) },
            supportingContent = {
                Text("${entry.pc.host}:${entry.pc.port} · v${entry.pc.protocolVersion}")
            },
            trailingContent = {
                Text(
                    text = online,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (entry.isOnline) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                )
            },
            modifier = Modifier.heightIn(min = 72.dp),
        )
        HorizontalDivider()
    }
}
