package id.kemon.ui.devices

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import id.kemon.R
import id.kemon.discovery.DeviceListEntry
import id.kemon.discovery.DiscoveredPc
import id.kemon.pairing.SharedPreferencesPairedDeviceStore
import id.kemon.session.BatteryOptimizations
import id.kemon.session.SessionService
import id.kemon.session.SessionStatus
import id.kemon.ui.components.KemonButton
import id.kemon.ui.components.KemonButtonVariant
import id.kemon.ui.components.KemonCard
import id.kemon.ui.components.KemonCardVariant
import id.kemon.ui.components.KemonConnectionStatus
import id.kemon.ui.components.KemonIconTile
import id.kemon.ui.components.KemonPresenceDot
import id.kemon.ui.components.KemonStatusBadge
import id.kemon.ui.theme.KemonDimens
import id.kemon.ui.theme.KemonTheme

/**
 * FR-01 device list with the Sage & Lime theme applied. Discovery is owned by
 * [DeviceListViewModel] exactly as before; only presentation changed.
 */
@Composable
fun DeviceListScreen(
    onPair: (DiscoveredPc) -> Unit = {},
    onAddManual: () -> Unit = {},
    onOpenTouchpad: () -> Unit = {},
    /** UX-SPEC review fix 11: the Devices-card Connect is a Session start too. */
    onSessionConnect: () -> Unit = {},
    viewModel: DeviceListViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsState()
    val devices = state.devices()
    var batteryNeeded by remember { mutableStateOf(false) }

    // FR-04: refresh pairing marks on (re)entry, then the session card and the
    // battery banner react to the reconnect service's state.
    LaunchedEffect(Unit) {
        viewModel.refreshPairedDevices()
        batteryNeeded = viewModel.batteryOptimizationNeeded()
    }

    Scaffold(containerColor = KemonTheme.colors.surface) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(
                    horizontal = KemonDimens.PageMargin,
                    vertical = KemonDimens.GutterXl,
                ),
            verticalArrangement = Arrangement.spacedBy(KemonDimens.Section),
        ) {
            DeviceListHeader()
            SessionStatusCard(onConnect = onSessionConnect)
            if (batteryNeeded) {
                BatteryBanner()
            }
            SectionHeader(
                title = stringResource(R.string.available_on_wifi),
                trailing = stringResource(R.string.mdns_active),
            )
            KemonButton(
                text = stringResource(R.string.manual_add),
                onClick = onAddManual,
                variant = KemonButtonVariant.Secondary,
                leadingIcon = { Icon(Icons.Filled.Add, contentDescription = null) },
                modifier = Modifier.fillMaxWidth(),
            )
            if (devices.isEmpty()) {
                EmptyState(state.discoveryError)
            } else {
                devices.forEach { entry -> DeviceRow(entry, onPair, onOpenTouchpad) }
            }
        }
    }
}

/** The reconnect service's state, always visible while a Session may run. */
@Composable
private fun SessionStatusCard(onConnect: () -> Unit = {}) {
    val status by SessionService.status.collectAsState()
    val connectedHost by SessionService.connectedHost.collectAsState()
    val context = LocalContext.current
    val hasPaired = remember { SharedPreferencesPairedDeviceStore(context).all().isNotEmpty() }
    // No Paired Device: the Disconnected entry condition with nothing to
    // connect (UX-SPEC section 2) — the card hides. While suppressed (explicit
    // Disconnect) the red Disconnected badge + Connect stays, per section 2.
    if (!hasPaired) return
    val colors = KemonTheme.colors
    val type = KemonTheme.typography
    val (ui, label) = when (status) {
        SessionStatus.Connected ->
            KemonConnectionStatus.Connected to stringResource(R.string.session_status_connected)
        SessionStatus.Reconnecting ->
            KemonConnectionStatus.Reconnecting to stringResource(R.string.session_status_reconnecting)
        SessionStatus.Disconnected ->
            KemonConnectionStatus.Disconnected to stringResource(R.string.session_status_disconnected)
    }

    KemonCard(variant = KemonCardVariant.Elevated) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(KemonDimens.GutterMd),
        ) {
            KemonIconTile(
                containerColor = colors.primaryContainer,
                contentColor = colors.onPrimaryContainer,
            ) {
                Icon(
                    imageVector = Icons.Filled.Wifi,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(text = label, style = type.titleMedium, color = colors.onSurface)
                val host = connectedHost
                if (status == SessionStatus.Connected && !host.isNullOrBlank()) {
                    Text(
                        text = host,
                        style = type.monoSmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                if (status == SessionStatus.Disconnected) {
                    KemonButton(
                        text = stringResource(R.string.session_action_connect),
                        onClick = {
                            SessionService.connect(context)
                            onConnect()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            KemonStatusBadge(status = ui, label = label)
        }
    }
}

/** FR-04: guides the user through the battery-optimization exception. */
@Composable
private fun BatteryBanner() {
    val context = LocalContext.current
    val colors = KemonTheme.colors
    val type = KemonTheme.typography
    KemonCard(variant = KemonCardVariant.Elevated) {
        Text(
            text = stringResource(R.string.battery_banner_title),
            style = type.titleMedium,
            color = colors.onSurface,
        )
        Text(
            text = stringResource(R.string.battery_banner_text),
            style = type.bodyMedium,
            color = colors.onSurfaceVariant,
        )
        KemonButton(
            text = stringResource(R.string.battery_banner_button),
            onClick = { runCatching { context.startActivity(BatteryOptimizations.requestIntent(context)) } },
            variant = KemonButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun DeviceListHeader() {
    val colors = KemonTheme.colors
    val type = KemonTheme.typography
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(KemonDimens.GutterMd),
    ) {
        KemonIconTile(
            size = KemonDimens.IconTileSmall,
            containerColor = colors.primaryContainer,
            contentColor = colors.onPrimaryContainer,
        ) {
            Icon(
                imageVector = Icons.Filled.Mouse,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
            )
        }
        Column {
            Text(
                text = stringResource(R.string.app_name),
                style = type.headlineMedium,
                color = colors.onSurface,
            )
            Text(
                text = stringResource(R.string.app_subtitle),
                style = type.monoSmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SectionHeader(title: String, trailing: String? = null) {
    val colors = KemonTheme.colors
    val type = KemonTheme.typography
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(text = title, style = type.labelMedium, color = colors.onSurfaceVariant)
        if (trailing != null) {
            Text(text = trailing, style = type.labelSmall, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun DeviceRow(
    entry: DeviceListEntry,
    onPair: (DiscoveredPc) -> Unit,
    onOpenTouchpad: () -> Unit,
) {
    val colors = KemonTheme.colors
    val type = KemonTheme.typography
    // FR-01 discovery reports the row's own online/offline; the session
    // card above carries the FR-04 reconnect state.
    val status = if (entry.isOnline) {
        KemonConnectionStatus.Connected
    } else {
        KemonConnectionStatus.Disconnected
    }
    val statusLabel = stringResource(
        if (entry.isOnline) R.string.status_online else R.string.status_offline,
    )

    KemonCard(variant = KemonCardVariant.Action) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(KemonDimens.GutterMd),
        ) {
            KemonIconTile {
                Icon(
                    imageVector = Icons.Filled.DesktopWindows,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(KemonDimens.GutterSm),
                ) {
                    Text(
                        text = entry.pc.name,
                        style = type.titleMedium,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    KemonPresenceDot(status = status, contentDescription = statusLabel)
                }
                Text(
                    text = "${entry.pc.host}:${entry.pc.port} · v${entry.pc.protocolVersion}",
                    style = type.monoSmall,
                    color = colors.onSurfaceVariant,
                )
            }
            KemonStatusBadge(status = status, label = statusLabel)
        }
        KemonButton(
            text = stringResource(R.string.pair_device),
            onClick = { onPair(entry.pc) },
            variant = KemonButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
        // FR-05: a paired PC opens the touchpad; the Session service owns
        // the (re)connection, so the entry needs no online state of its own.
        if (entry.isPaired) {
            KemonButton(
                text = stringResource(R.string.touchpad_open),
                onClick = onOpenTouchpad,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun EmptyState(error: String?) {
    val colors = KemonTheme.colors
    val type = KemonTheme.typography
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = KemonDimens.Section * 2),
        verticalArrangement = Arrangement.spacedBy(KemonDimens.GutterSm),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.no_pcs_found),
            style = type.headlineMedium,
            color = colors.onSurface,
        )
        Text(
            text = stringResource(R.string.no_pcs_hint),
            style = type.bodyMedium,
            color = colors.onSurfaceVariant,
        )
        if (error != null) {
            Text(
                text = stringResource(R.string.discovery_error, error),
                style = type.bodyMedium,
                color = colors.error,
            )
        }
    }
}
