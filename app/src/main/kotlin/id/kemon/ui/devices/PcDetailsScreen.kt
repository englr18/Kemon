package id.kemon.ui.devices

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import id.kemon.R
import id.kemon.pairing.DeviceIdentity
import id.kemon.pairing.SharedPreferencesPairedDeviceStore
import id.kemon.pairing.TlsControlChannel
import id.kemon.pairing.phoneDisplayName
import id.kemon.session.DeviceRevoker
import id.kemon.session.PairedDevices
import id.kemon.session.SessionService
import id.kemon.ui.components.KemonButton
import id.kemon.ui.components.KemonButtonVariant
import id.kemon.ui.components.KemonCard
import id.kemon.ui.components.KemonCardVariant
import id.kemon.ui.components.KemonIconButton
import id.kemon.ui.theme.KemonDimens
import id.kemon.ui.theme.KemonTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** Reverse of the Device Identity id hex; null when not valid hex bytes. */
fun String?.hexToByteArrayOrNull(): ByteArray? {
    val text = this ?: return null
    if (text.isEmpty() || text.length % 2 != 0) return null
    return runCatching {
        ByteArray(text.length / 2) { index ->
            text.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }.getOrNull()
}

/**
 * A9 PC details (UX-SPEC A9, issue #19): editable Display Name, address,
 * last-connected, and Remove this PC — reached from the Paired-row menu,
 * online or offline. The rename/revoke logic migrated here from the retired
 * Settings Paired-devices section: rename is per-side cosmetic, trimmed,
 * blank rejected, capped at 64 characters; remove asks for confirmation,
 * then takes immediate effect (best-effort notify-PC, local entry deleted,
 * Session stopped when it was the last Paired Device).
 */
@Composable
fun PcDetailsScreen(
    deviceIdHex: String,
    onBack: () -> Unit = {},
    onRemoved: () -> Unit = {},
) {
    val context = LocalContext.current
    val store = remember { SharedPreferencesPairedDeviceStore(context) }
    val identity = remember { DeviceIdentity.loadOrCreate(context, phoneDisplayName()) }
    val scope = rememberCoroutineScope()
    var version by remember { mutableStateOf(0) }
    var draft by remember(deviceIdHex) { mutableStateOf("") }
    var confirmRemove by remember { mutableStateOf(false) }
    var draftInitialized by remember(deviceIdHex) { mutableStateOf(false) }

    // Re-read on every mutation of this screen; Devices refreshes its Paired
    // marks from the store when it reappears.
    val deviceId = remember(deviceIdHex) { deviceIdHex.hexToByteArrayOrNull() }
    val device = remember(version, deviceId) {
        deviceId?.let { store.findByDeviceId(it) }
    }
    if (!draftInitialized && device != null) {
        draft = device.displayName
        draftInitialized = true
    }

    val manager = remember(store) {
        PairedDevices(
            allDevices = { store.all() },
            renameDevice = { id, name -> store.rename(id, name) },
            revokeDevice = { id -> store.revoke(id) },
            notifyPc = { paired ->
                // Best effort: opening the channel is the only failure mode
                // worth catching here; the local removal proceeds regardless.
                val host = paired.host
                val port = paired.port
                if (host == null || port == null) {
                    false
                } else {
                    val channel = TlsControlChannel(
                        identity.sslContext(),
                        connectTimeoutMs = REMOVE_TIMEOUT_MS,
                        readTimeoutMs = REMOVE_TIMEOUT_MS,
                    )
                    try {
                        channel.connect(host, port)
                        DeviceRevoker(paired.pcFp).revoke(channel)
                    } catch (_: Exception) {
                        channel.close()
                        false
                    }
                }
            },
        )
    }

    val colors = KemonTheme.colors
    val type = KemonTheme.typography
    val trimmed = draft.trim()
    val nameBlank = trimmed.isEmpty()
    val nameTooLong = trimmed.length > PairedDevices.MAX_DISPLAY_NAME_LENGTH

    Scaffold(containerColor = KemonTheme.colors.surface) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(
                    horizontal = KemonDimens.PageMargin,
                    vertical = KemonDimens.GutterLg,
                ),
            verticalArrangement = Arrangement.spacedBy(KemonDimens.Section),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(KemonDimens.GutterMd),
            ) {
                KemonIconButton(
                    icon = {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.pairing_back),
                        )
                    },
                    onClick = onBack,
                )
                Text(
                    text = stringResource(R.string.pc_details_title),
                    style = type.titleLarge,
                    color = colors.onSurface,
                )
            }

            if (device == null) {
                KemonCard(variant = KemonCardVariant.Elevated) {
                    Text(
                        text = stringResource(R.string.pc_details_not_found),
                        style = type.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
            } else {
                KemonCard(variant = KemonCardVariant.Elevated) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.pc_details_display_name)) },
                        isError = nameTooLong,
                        supportingText = if (nameTooLong) {
                            { Text(stringResource(R.string.pc_details_name_too_long)) }
                        } else {
                            null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    KemonButton(
                        text = stringResource(R.string.pc_details_save_name),
                        onClick = {
                            if (manager.rename(device.deviceId, draft) != null) {
                                version++
                            }
                        },
                        variant = KemonButtonVariant.Secondary,
                        enabled = !nameBlank && !nameTooLong,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    val address = listOfNotNull(device.host, device.port?.toString())
                        .joinToString(":")
                    if (address.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.pc_details_address),
                            style = type.labelMedium,
                            color = colors.onSurfaceVariant,
                        )
                        Text(
                            text = address,
                            style = type.monoMedium,
                            color = colors.onSurface,
                        )
                    }

                    // lastUsedAtMs is the last Session time (persisted by the
                    // Session service on connect); fall back to pairing time.
                    val lastConnectedMs = device.lastUsedAtMs ?: device.createdAtMs
                    Text(
                        text = stringResource(R.string.pc_details_last_connected),
                        style = type.labelMedium,
                        color = colors.onSurfaceVariant,
                    )
                    Text(
                        text = if (device.lastUsedAtMs == null) {
                            stringResource(
                                R.string.pc_details_never_connected,
                            ) + " · " + formatLastConnected(lastConnectedMs)
                        } else {
                            formatLastConnected(lastConnectedMs)
                        },
                        style = type.bodyMedium,
                        color = colors.onSurface,
                    )
                }

                KemonButton(
                    text = stringResource(R.string.pc_details_remove),
                    onClick = { confirmRemove = true },
                    variant = KemonButtonVariant.Secondary,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }

    if (confirmRemove && device != null) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(stringResource(R.string.pc_details_remove_title)) },
            text = { Text(stringResource(R.string.pc_details_remove_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRemove = false
                        scope.launch {
                            // Notify the PC off the UI thread, then delete
                            // locally and stop the reconnect loop if this was
                            // the last Paired Device (FR-11).
                            withContext(Dispatchers.IO) { manager.revoke(device.deviceId) }
                            version++
                            SessionService.stopIfNoDevices(context, store.all().isNotEmpty())
                            onRemoved()
                        }
                    },
                ) {
                    Text(stringResource(R.string.pc_details_remove))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = false }) {
                    Text(stringResource(R.string.pc_details_cancel))
                }
            },
        )
    }
}

/** Locale-aware date/time for the A9 last-connected line. */
private fun formatLastConnected(lastConnectedMs: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        .format(Date(lastConnectedMs))

private const val REMOVE_TIMEOUT_MS = 3_000
