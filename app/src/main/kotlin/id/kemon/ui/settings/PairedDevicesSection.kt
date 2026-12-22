package id.kemon.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.kemon.R
import id.kemon.pairing.DeviceIdentity
import id.kemon.pairing.PairedDevice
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
import id.kemon.ui.components.KemonIconTile
import id.kemon.ui.theme.KemonDimens
import id.kemon.ui.theme.KemonTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * FR-11 (Phone side): list, rename and revoke this Phone's Paired Devices,
 * the other half of the exact 1.0 settings subset (SPEC section 11).
 *
 * Identity is the Device Identity; the Display Name is cosmetic and
 * renameable here without touching the PC's own name for this Phone.
 * Revoking tells the PC first (best effort) so its entry and Session end
 * immediately, then deletes the local entry — the same PC may be paired
 * again later with a fresh code.
 */
@Composable
fun PairedDevicesSection(scope: CoroutineScope) {
    val context = LocalContext.current
    val store = remember { SharedPreferencesPairedDeviceStore(context) }
    val identity = remember { DeviceIdentity.loadOrCreate(context, phoneDisplayName()) }
    var version by remember { mutableStateOf(0) }
    var renamingId by remember { mutableStateOf<String?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    var revoking by remember { mutableStateOf<PairedDevice?>(null) }
    val connectedDevice by SessionService.connectedDevice.collectAsStateWithLifecycle()

    // Re-read on every mutation of this section; a paired device added by
    // the pairing flow appears when the user returns here.
    val devices = remember(version) { store.all() }
    val manager = remember(store, identity) {
        PairedDevices(
            allDevices = { store.all() },
            renameDevice = { id, name -> store.rename(id, name) },
            revokeDevice = { id -> store.revoke(id) },
            notifyPc = { device ->
                // Best effort: opening the channel is the only failure mode
                // worth catching here; the local revoke proceeds regardless.
                val host = device.host
                val port = device.port
                if (host == null || port == null) {
                    false
                } else {
                    val channel = TlsControlChannel(
                        identity.sslContext(),
                        connectTimeoutMs = REVOKE_TIMEOUT_MS,
                        readTimeoutMs = REVOKE_TIMEOUT_MS,
                    )
                    try {
                        channel.connect(host, port)
                        DeviceRevoker(device.pcFp).revoke(channel)
                    } catch (_: Exception) {
                        channel.close()
                        false
                    }
                }
            },
        )
    }

    val type = KemonTheme.typography
    val colors = KemonTheme.colors

    Column(verticalArrangement = Arrangement.spacedBy(KemonDimens.GutterMd)) {
        Text(
            text = stringResource(R.string.settings_paired_section),
            style = type.labelMedium,
            color = colors.onPrimaryContainer,
        )
        if (devices.isEmpty()) {
            KemonCard(variant = KemonCardVariant.Elevated) {
                Text(
                    text = stringResource(R.string.settings_no_paired_devices),
                    style = type.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }
        } else {
            devices.forEach { device ->
                val isConnected = connectedDevice?.deviceId?.contentEquals(device.deviceId) == true
                val isRenaming = renamingId == device.idHex
                PairedDeviceRow(
                    device = device,
                    isConnected = isConnected,
                    isRenaming = isRenaming,
                    renameDraft = renameDraft,
                    onRenameDraftChange = { renameDraft = it },
                    onStartRename = {
                        renamingId = device.idHex
                        renameDraft = device.displayName
                    },
                    onCancelRename = { renamingId = null },
                    onSaveRename = {
                        if (manager.rename(device.deviceId, renameDraft) != null) {
                            renamingId = null
                            version++
                        }
                    },
                    onRevoke = { revoking = device },
                )
            }
        }
    }

    revoking?.let { device ->
        AlertDialog(
            onDismissRequest = { revoking = null },
            title = { Text(stringResource(R.string.settings_revoke_confirm_title)) },
            text = {
                Text(stringResource(R.string.settings_revoke_confirm_body, device.displayName))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        revoking = null
                        scope.launch {
                            // Notify the PC off the UI thread, then delete
                            // locally and stop the reconnect loop if this was
                            // the last Paired Device (FR-11).
                            withContext(Dispatchers.IO) { manager.revoke(device.deviceId) }
                            version++
                            SessionService.stopIfNoDevices(context, store.all().isNotEmpty())
                        }
                    },
                ) {
                    Text(stringResource(R.string.settings_revoke_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { revoking = null }) {
                    Text(stringResource(R.string.settings_revoke_cancel))
                }
            },
        )
    }
}

@Composable
private fun PairedDeviceRow(
    device: PairedDevice,
    isConnected: Boolean,
    isRenaming: Boolean,
    renameDraft: String,
    onRenameDraftChange: (String) -> Unit,
    onStartRename: () -> Unit,
    onCancelRename: () -> Unit,
    onSaveRename: () -> Unit,
    onRevoke: () -> Unit,
) {
    val type = KemonTheme.typography
    val colors = KemonTheme.colors
    KemonCard(variant = KemonCardVariant.Elevated) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(KemonDimens.GutterMd),
        ) {
            KemonIconTile {
                Icon(
                    imageVector = Icons.Filled.DesktopWindows,
                    contentDescription = null,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                if (isRenaming) {
                    OutlinedTextField(
                        value = renameDraft,
                        onValueChange = onRenameDraftChange,
                        singleLine = true,
                        label = { Text(stringResource(R.string.settings_rename_label)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Text(
                        text = device.displayName,
                        style = type.titleMedium,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val address = listOfNotNull(device.host, device.port?.toString())
                    .joinToString(":")
                Column {
                    if (isConnected) {
                        Text(
                            text = stringResource(R.string.settings_connected),
                            style = type.bodyMedium,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    if (address.isNotEmpty()) {
                        Text(
                            text = address,
                            style = type.monoSmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    // The Device Identity distinguishes a stale entry from a
                    // fresh same-named one; show its short form so they are
                    // telling apart (SPEC section 6.8).
                    Text(
                        text = stringResource(
                            R.string.settings_device_identity,
                            device.idHex.take(8),
                        ),
                        style = type.monoSmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            if (isRenaming) {
                KemonIconButton(
                    icon = {
                        Icon(
                            Icons.Filled.Check,
                            contentDescription = stringResource(R.string.settings_rename_save),
                        )
                    },
                    onClick = onSaveRename,
                    enabled = renameDraft.isNotBlank(),
                )
                KemonIconButton(
                    icon = {
                        Icon(
                            Icons.Filled.Edit,
                            contentDescription = stringResource(R.string.settings_rename_cancel),
                        )
                    },
                    onClick = onCancelRename,
                )
            } else {
                KemonIconButton(
                    icon = {
                        Icon(
                            Icons.Filled.Edit,
                            contentDescription = stringResource(R.string.settings_rename_action),
                        )
                    },
                    onClick = onStartRename,
                )
            }
        }
        if (!isRenaming) {
            KemonButton(
                text = stringResource(R.string.settings_revoke_action),
                onClick = onRevoke,
                variant = KemonButtonVariant.Secondary,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = KemonDimens.GutterMd),
            )
        }
    }
}

private const val REVOKE_TIMEOUT_MS = 3_000
