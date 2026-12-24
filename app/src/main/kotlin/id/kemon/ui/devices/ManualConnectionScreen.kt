package id.kemon.ui.devices

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import id.kemon.R
import id.kemon.connection.ManualConnectionParseResult
import id.kemon.connection.ManualConnectionParser
import id.kemon.connection.ManualPc
import id.kemon.connection.ManualHostError
import id.kemon.connection.ManualPortError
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

/**
 * FR-02 manual connection: the documented fallback for when the router blocks
 * mDNS, including AP-isolated networks with blocked multicast. The user types
 * the PC's IPv4 address and the agent port; a valid entry routes via
 * [onConnect] — to Pairing for an unpaired PC, or to Touchpad for an
 * already-paired one (UX-SPEC A3, issue #19). An unreachable address shows
 * check-IP/port/firewall guidance instead of a generic pairing error.
 *
 * [probe] does that reachability check off the UI thread: it returns true
 * when the address answers, so the caller can route without navigating to a
 * pairing error. The default probe says reachable (preserving the old flow).
 */
@Composable
fun ManualConnectionScreen(
    onBack: () -> Unit,
    onConnect: (ManualPc) -> Unit,
    probe: suspend (ManualPc) -> Boolean = { true },
) {
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf(ManualPc.DEFAULT_PORT.toString()) }
    var submitted by remember { mutableStateOf(false) }
    var unreachable by remember { mutableStateOf(false) }
    var probing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val parsed = ManualConnectionParser.parse(host, port)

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
            Row(verticalAlignment = Alignment.CenterVertically) {
                KemonIconButton(icon = {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.pairing_back))
                }, onClick = onBack)
                Column(modifier = Modifier.padding(start = KemonDimens.GutterMd)) {
                    Text(
                        text = stringResource(R.string.manual_title),
                        style = KemonTheme.typography.headlineMedium,
                        color = KemonTheme.colors.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.manual_subtitle),
                        style = KemonTheme.typography.bodyMedium,
                        color = KemonTheme.colors.onSurfaceVariant,
                    )
                }
            }

            KemonCard(variant = KemonCardVariant.Elevated) {
                Text(
                    text = stringResource(R.string.manual_hint),
                    style = KemonTheme.typography.bodyMedium,
                    color = KemonTheme.colors.onSurfaceVariant,
                )

                val hostError = (parsed as? ManualConnectionParseResult.Invalid)?.hostError
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text(stringResource(R.string.pairing_host)) },
                    singleLine = true,
                    textStyle = KemonTheme.typography.monoMedium,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    isError = submitted && hostError != null,
                    supportingText = {
                        if (submitted && hostError != null) {
                            Text(
                                text = stringResource(
                                    if (hostError == ManualHostError.Blank) {
                                        R.string.manual_host_blank
                                    } else {
                                        R.string.manual_host_not_ip
                                    },
                                ),
                                color = KemonTheme.colors.error,
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                val portError = (parsed as? ManualConnectionParseResult.Invalid)?.portError
                OutlinedTextField(
                    value = port,
                    onValueChange = { input -> port = input.filter(Char::isDigit).take(5) },
                    label = { Text(stringResource(R.string.pairing_port)) },
                    singleLine = true,
                    textStyle = KemonTheme.typography.monoMedium,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = submitted && portError != null,
                    supportingText = {
                        if (submitted && portError != null) {
                            Text(
                                text = stringResource(
                                    if (portError == ManualPortError.Blank) {
                                        R.string.manual_port_blank
                                    } else {
                                        R.string.manual_port_range
                                    },
                                ),
                                color = KemonTheme.colors.error,
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                if (unreachable) {
                    Text(
                        text = stringResource(R.string.manual_unreachable),
                        style = KemonTheme.typography.bodyMedium,
                        color = KemonTheme.colors.error,
                    )
                }

                KemonButton(
                    text = stringResource(R.string.pairing_connect),
                    onClick = {
                        submitted = true
                        unreachable = false
                        val valid = parsed as? ManualConnectionParseResult.Valid
                        if (valid != null && !probing) {
                            probing = true
                            scope.launch {
                                val reachable = withContext(Dispatchers.IO) {
                                    runCatching { probe(valid.pc) }.getOrDefault(false)
                                }
                                probing = false
                                if (reachable) {
                                    onConnect(valid.pc)
                                } else {
                                    // A3: an unreachable manual target shows
                                    // check-IP/port/firewall guidance instead
                                    // of a generic pairing error.
                                    unreachable = true
                                }
                            }
                        }
                    },
                    enabled = !probing,
                    variant = KemonButtonVariant.Primary,
                    leadingIcon = {
                        Icon(Icons.Filled.Lan, contentDescription = null)
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
