package id.kemon.ui.devices

import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import id.kemon.R
import id.kemon.discovery.DeviceListEntry
import id.kemon.discovery.DeviceRowSubtitle
import id.kemon.discovery.DiscoveredPc
import id.kemon.discovery.PcDisplay
import id.kemon.pairing.PairedDevice
import id.kemon.pairing.SharedPreferencesPairedDeviceStore
import id.kemon.session.BatteryOptimizations
import id.kemon.session.DisconnectedReason
import id.kemon.session.RevokedPairingRoute
import id.kemon.session.SessionEndPlanner
import id.kemon.session.SessionService
import id.kemon.session.SessionStatus
import id.kemon.session.SharedPreferencesSessionSuppression
import id.kemon.ui.components.KemonButton
import id.kemon.ui.components.KemonButtonVariant
import id.kemon.ui.components.KemonCard
import id.kemon.ui.components.KemonDisconnectedDetail
import id.kemon.ui.components.KemonCardVariant
import id.kemon.ui.components.KemonConnectionStatus
import id.kemon.ui.components.KemonIconButton
import id.kemon.ui.components.KemonIconTile
import id.kemon.ui.components.KemonPresenceDot
import id.kemon.ui.components.KemonStatusBadge
import id.kemon.ui.theme.KemonDimens
import id.kemon.ui.theme.KemonTheme
import java.text.DateFormat
import java.util.Date

/**
 * FR-01 device list with the Sage & Lime theme applied. Discovery is owned by
 * [DeviceListViewModel] exactly as before; only presentation changed.
 *
 * Issue #19 (UX-SPEC A2): two sections — **Paired** (every Paired Device,
 * last-used first, shown even offline, row tap connects) and **Discovered**
 * (unpaired only). The per-PC menu on a Paired row opens A9 PC details.
 */
@Composable
fun DeviceListScreen(
    onPair: (DiscoveredPc) -> Unit = {},
    onAddManual: () -> Unit = {},
    /** Paired-row tap: open Touchpad connecting to THAT Paired Device. */
    onOpenTouchpad: (PairedDevice) -> Unit = {},
    /** UX-SPEC review fix 11: the Devices-card Connect is a Session start too. */
    onSessionConnect: () -> Unit = {},
    /** Issue #24: Pair again from the revoked Devices surface. */
    onPairAgain: (RevokedPairingRoute) -> Unit = {},
    onOpenPcDetails: (PairedDevice) -> Unit = {},
    /** Issue #23 (Q13): the pairing-failure reason shown on return. */
    pairingFailureMessage: String? = null,
    onDismissPairingFailure: () -> Unit = {},
    viewModel: DeviceListViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsState()
    val sessionStatus by SessionService.status.collectAsState()
    val paired = state.paired()
    val discovered = state.discovered()
    // Issue #24: a revocation may have deleted the entry while Devices was
    // covered; refresh the Paired marks when the Session lands Disconnected
    // so the row leaves the list immediately (review fix 2). ON_RESUME
    // remains the other refresh trigger.
    LaunchedEffect(sessionStatus) {
        if (sessionStatus == SessionStatus.Disconnected) {
            viewModel.refreshPairedDevices()
        }
    }
    var batteryNeeded by remember { mutableStateOf(false) }

    // FR-04: refresh pairing marks whenever Devices becomes visible again
    // (ON_RESUME after returning from A9/pairing) — the store is the truth
    // and this screen's retained state goes stale while it is covered
    // (issue #19 manual-testing defect 1). The trigger depends only on the
    // lifecycle, never on state the refresh mutates; the battery-banner
    // check rides along. Removing the observer on dispose ends it cleanly.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (DevicesReturnRefresh.shouldRefreshOn(event)) {
                viewModel.refreshPairedDevices()
                batteryNeeded = viewModel.batteryOptimizationNeeded()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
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
            // Issue #23 (Q13): reject/timeout/expiry/cancel return to
            // Devices with the reason; shown until dismissed.
            pairingFailureMessage?.let { reason ->
                PairingFailureLine(reason = reason, onDismiss = onDismissPairingFailure)
            }
            SessionStatusCard(onConnect = onSessionConnect, onPairAgain = onPairAgain)
            if (batteryNeeded) {
                BatteryBanner()
            }

            // A2 (Q2): Paired always lists every Paired Device when one
            // exists — online or offline — last-used first. Tapping any
            // Paired row opens Touchpad and connects (review fix 3); the
            // per-PC menu opens A9.
            if (paired.isNotEmpty()) {
                SectionHeader(title = stringResource(R.string.devices_section_paired))
                Text(
                    text = stringResource(R.string.devices_paired_hint),
                    style = KemonTheme.typography.bodyMedium,
                    color = KemonTheme.colors.onSurfaceVariant,
                )
                paired.forEach { entry ->
                    PairedDeviceRow(
                        entry = entry,
                        onRowTap = onOpenTouchpad,
                        onOpenDetails = onOpenPcDetails,
                    )
                }
            }

            // A2 (Q2): Discovered holds unpaired PCs only — a paired PC
            // never duplicates here (its row lives under Paired above).
            SectionHeader(
                title = stringResource(R.string.devices_section_discovered),
                trailing = stringResource(R.string.mdns_active),
            )
            if (paired.isEmpty() && discovered.isEmpty()) {
                // Nothing paired and nothing discovered: the full
                // causes-plus-Retry empty state (issue #19 screenshot
                // review). Add manually follows its copy below.
                EmptyState(
                    error = state.discoveryError,
                    onRetry = { viewModel.retryDiscovery() },
                )
                KemonButton(
                    text = stringResource(R.string.manual_add),
                    onClick = onAddManual,
                    variant = KemonButtonVariant.Secondary,
                    leadingIcon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else if (discovered.isEmpty()) {
                // A Paired Device exists: a quiet muted line, not the full
                // empty state. Add manually still follows its copy below.
                Text(
                    text = stringResource(R.string.devices_no_discovered),
                    style = KemonTheme.typography.bodyMedium,
                    color = KemonTheme.colors.onSurfaceVariant,
                )
                KemonButton(
                    text = stringResource(R.string.manual_add),
                    onClick = onAddManual,
                    variant = KemonButtonVariant.Secondary,
                    leadingIcon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                KemonButton(
                    text = stringResource(R.string.manual_add),
                    onClick = onAddManual,
                    variant = KemonButtonVariant.Secondary,
                    leadingIcon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    modifier = Modifier.fillMaxWidth(),
                )
                discovered.forEach { entry -> DiscoveredDeviceRow(entry, onPair) }
                // Issue #19 review fix: a discovery error stays visible (with
                // Retry) even beside a stale discovered row, instead of
                // vanishing behind it.
                state.discoveryError?.let { error ->
                    DiscoveryErrorLine(
                        error = error,
                        onRetry = { viewModel.retryDiscovery() },
                    )
                }
            }
        }
    }
}

/** The reconnect service's state, always visible while a Session may run. */
@Composable
private fun SessionStatusCard(
    onConnect: () -> Unit = {},
    onPairAgain: (RevokedPairingRoute) -> Unit = {},
) {
    val status by SessionService.status.collectAsState()
    val liveReason by SessionService.disconnectedReason.collectAsState()
    val revokedRoute by SessionService.revokedPairingRoute.collectAsState()
    val connectedDevice by SessionService.connectedDevice.collectAsState()
    val context = LocalContext.current
    val pairedStore = remember { SharedPreferencesPairedDeviceStore(context) }
    // Display-name ticket: resolve the live Paired Device against the store
    // by id so an A9 rename is reflected here too (this card's composition
    // is disposed while A9 covers Devices, so the re-read happens on return).
    val displayDevice = remember(connectedDevice) {
        connectedDevice?.let { device ->
            pairedStore.findByDeviceId(device.deviceId) ?: device
        }
    }
    // Issue #24 AC4: a cold relaunched preempted Phone never starts the
    // service, so Devices reads the persisted reason at composition — the
    // in-memory flow above is null on that path.
    val persisted = remember(status, liveReason) {
        val suppression = SharedPreferencesSessionSuppression(context)
        SessionEndPlanner.coldReason(
            suppression.disconnectedReason,
            suppressed = suppression.isExplicitlyDisconnected,
        )
    }
    val disconnectedReason = liveReason ?: persisted
    val hasPaired = remember(status) {
        pairedStore.all().isNotEmpty()
    }
    // No Paired Device: the Disconnected entry condition with nothing to
    // connect (UX-SPEC section 2) — the card hides. While suppressed (explicit
    // Disconnect) the red Disconnected badge + Connect stays, per section 2.
    // Issue #24: a revoked pairing keeps the card (Pairing removed + Pair
    // again) even though its entry is gone — that surface replaces Connect.
    val revoked = disconnectedReason == DisconnectedReason.Revoked
    if (!hasPaired && !revoked) return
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

    // Layout (issue #22 manual-testing fix): the Connect button used to sit
    // inside the weighted title column while Disconnected, squeezing the
    // title into the button and letting the 48dp pill overlap the title
    // area with the badge floating at the right. Title, subtitle, and badge
    // now share one clean top row in every state; the Connect action drops
    // full-width below them with a gap, so nothing can squeeze or overlap
    // in Connected, Reconnecting, or Disconnected.
    // Display-name ticket: while Connected the title is the connected PC's
    // Display Name (the badge beside it carries the state, as today) and no
    // address appears; in the other states the title stays the state label.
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
                Text(
                    text = if (status == SessionStatus.Connected) {
                        PcDisplay.pairedTitle(displayDevice) ?: label
                    } else {
                        label
                    },
                    style = type.titleMedium,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // Issue #24 (UX-SPEC section 2): the preempted reason names
                // that another device connected, outside the badge. The
                // badge above stays the short "Disconnected" label.
                if (status == SessionStatus.Disconnected &&
                    disconnectedReason == DisconnectedReason.Preempted
                ) {
                    Text(
                        text = stringResource(R.string.session_reason_preempted),
                        style = type.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            KemonStatusBadge(status = ui, label = label)
        }
        // Issue #24 (Q21): revoked shows Pairing removed + Pair again
        // instead of plain Connect; preempted keeps Connect (the explicit
        // retake — the Paired-row tap is the same action, AC3).
        if (status == SessionStatus.Disconnected && disconnectedReason == DisconnectedReason.Revoked) {
            KemonDisconnectedDetail(
                reason = DisconnectedReason.Revoked,
                revokedRoute = revokedRoute,
                onPairAgain = onPairAgain,
            )
        } else if (status == SessionStatus.Disconnected) {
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
}

/** Issue #23 (Q13): the pairing failure reason on return to Devices. */
@Composable
private fun PairingFailureLine(reason: String, onDismiss: () -> Unit) {
    val colors = KemonTheme.colors
    val type = KemonTheme.typography
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(KemonDimens.GutterSm),
    ) {
        Text(
            text = reason,
            style = type.bodyMedium,
            color = colors.error,
        )
        KemonButton(
            text = stringResource(R.string.pairing_failure_dismiss),
            onClick = onDismiss,
            variant = KemonButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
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

/** FR-01 advertisement presence as a row status + label (shared by both row kinds). */
@Composable
private fun rowStatus(entry: DeviceListEntry): Pair<KemonConnectionStatus, String> {
    val status = if (entry.isOnline) {
        KemonConnectionStatus.Connected
    } else {
        KemonConnectionStatus.Disconnected
    }
    val label = stringResource(
        if (entry.isOnline) R.string.status_online else R.string.status_offline,
    )
    return status to label
}

/**
 * A Paired row (issue #19, review fix 3): tapping anywhere on the row opens
 * Touchpad and connects to THAT PC — online or offline; the Session service
 * owns the (re)connection, so an offline row needs no online state of its
 * own. The per-PC menu (⋮) opens A9 PC details, available while offline
 * too. There is no always-shown "Pair device" button on paired rows.
 */
@Composable
private fun PairedDeviceRow(
    entry: DeviceListEntry,
    onRowTap: (PairedDevice) -> Unit,
    onOpenDetails: (PairedDevice) -> Unit,
) {
    val colors = KemonTheme.colors
    val type = KemonTheme.typography
    val (status, statusLabel) = rowStatus(entry)
    var menuOpen by remember(entry.pc.instanceId) { mutableStateOf(false) }
    val device = entry.pairedDevice

    KemonCard(variant = KemonCardVariant.Action) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { device?.let(onRowTap) },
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
                // Issue #19 screenshot review: ONE presence indicator (the
                // leading status dot) and a single-line subtitle —
                // the dot next to the name plus a badge duplicated it.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(KemonDimens.GutterSm),
                ) {
                    KemonPresenceDot(status = status, contentDescription = statusLabel)
                    Text(
                        text = entry.pc.name,
                        style = type.titleMedium,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                // Display-name ticket: a Paired row's subtitle is its
                // last-connected information, never the address/port (the
                // address stays on the A9 detail screen).
                if (PcDisplay.rowSubtitle(entry) == DeviceRowSubtitle.LastConnected) {
                    val lastConnected = entry.lastUsedAtMs ?: entry.pairedDevice?.lastUsedAtMs
                    Text(
                        text = lastConnected?.let {
                            stringResource(R.string.devices_last_connected, formatLastConnected(it))
                        } ?: stringResource(R.string.pc_details_never_connected),
                        style = type.monoSmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(KemonDimens.GutterSm))
            Box {
                KemonIconButton(
                    icon = {
                        Icon(
                            Icons.Filled.MoreVert,
                            contentDescription = stringResource(
                                R.string.devices_menu_label,
                                entry.pc.name,
                            ),
                        )
                    },
                    onClick = { menuOpen = true },
                    modifier = Modifier.size(KemonDimens.MinTouchTarget),
                )
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.devices_menu_details)) },
                        onClick = {
                            menuOpen = false
                            device?.let(onOpenDetails)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.devices_menu_close)) },
                        onClick = { menuOpen = false },
                    )
                }
            }
        }
    }
}

/** A Discovered row: tapping it starts pairing for that PC. */
@Composable
private fun DiscoveredDeviceRow(
    entry: DeviceListEntry,
    onPair: (DiscoveredPc) -> Unit,
) {
    val colors = KemonTheme.colors
    val type = KemonTheme.typography
    // FR-01 discovery reports the row's own online/offline; the session
    // card above carries the FR-04 reconnect state.
    val (status, statusLabel) = rowStatus(entry)

    KemonCard(variant = KemonCardVariant.Action) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onPair(entry.pc) },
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
                // Issue #19 screenshot review: ONE presence indicator (the
                // leading dot) — same cleanup as the Paired row; the badge
                // duplicated the dot.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(KemonDimens.GutterSm),
                ) {
                    KemonPresenceDot(status = status, contentDescription = statusLabel)
                    Text(
                        text = entry.pc.name,
                        style = type.titleMedium,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                // Display-name ticket: a Discovered PC that reports its name
                // shows no address subtitle; the address remains only where
                // no name is known yet (a manually typed PC).
                if (PcDisplay.rowSubtitle(entry) == DeviceRowSubtitle.Address) {
                    Text(
                        text = "${entry.pc.host}:${entry.pc.port} · v${entry.pc.protocolVersion}",
                        style = type.monoSmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        KemonButton(
            text = stringResource(R.string.pair_device),
            onClick = { onPair(entry.pc) },
            variant = KemonButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** Discovery error + Retry beside a stale discovered row (issue #19 review fix). */
@Composable
private fun DiscoveryErrorLine(
    error: String,
    onRetry: () -> Unit,
) {
    val colors = KemonTheme.colors
    val type = KemonTheme.typography
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(KemonDimens.GutterSm),
    ) {
        Text(
            text = stringResource(R.string.discovery_error, error),
            style = type.bodyMedium,
            color = colors.error,
        )
        KemonButton(
            text = stringResource(R.string.devices_retry),
            onClick = onRetry,
            variant = KemonButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * A2 empty state (issue #19): explains the likely local causes — same Wi-Fi,
 * agent running, router client isolation / blocked mDNS — and offers Retry
 * (restarts discovery) with Add manually already always visible above. No
 * Wi-Fi at all links toward Wi-Fi settings instead.
 */
@Composable
private fun EmptyState(
    error: String?,
    onRetry: () -> Unit,
) {
    val colors = KemonTheme.colors
    val type = KemonTheme.typography
    val context = LocalContext.current
    // Re-read connectivity on every recomposition, not just on error change:
    // joining/leaving Wi-Fi while this is shown must update the link.
    val noWifi = !isWifiConnected(context)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = KemonDimens.Section * 2),
        verticalArrangement = Arrangement.spacedBy(KemonDimens.GutterSm),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Issue #19 manual-testing defect 2: this is guidance copy, not a
        // headline — body size, consistent with the rest of the screen.
        Text(
            text = stringResource(R.string.no_pcs_found),
            style = type.bodyMedium,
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
        KemonButton(
            text = stringResource(R.string.devices_retry),
            onClick = onRetry,
            variant = KemonButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
        if (noWifi) {
            Text(
                text = stringResource(R.string.devices_no_wifi_hint),
                style = type.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            KemonButton(
                text = stringResource(R.string.devices_wifi_settings),
                onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_WIFI_SETTINGS),
                        )
                    }
                },
                variant = KemonButtonVariant.Secondary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Locale-aware date/time for a Paired row's last-connected subtitle (same format as A9). */
private fun formatLastConnected(lastConnectedMs: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        .format(Date(lastConnectedMs))

/** True when the Phone is on Wi-Fi (the transport mDNS discovery needs). */
private fun isWifiConnected(context: android.content.Context): Boolean {
    val connectivity =
        context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager ?: return true
    val network = connectivity.activeNetwork ?: return false
    val capabilities = connectivity.getNetworkCapabilities(network) ?: return false
    return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
}
