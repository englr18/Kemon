package id.kemon.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import id.kemon.R
import id.kemon.settings.SharedPreferencesSettingsStore
import id.kemon.ui.components.KemonIconButton
import id.kemon.ui.components.KemonToggle
import id.kemon.ui.components.KemonToggleVariant
import id.kemon.ui.theme.KemonDimens
import id.kemon.ui.theme.KemonTheme

/**
 * The exact 1.0 settings subset (SPEC section 11): paired-device management
 * (FR-11) and scroll-direction inversion (FR-05). Nothing else —
 * sensitivity, acceleration, theme and vibration are 1.1.
 *
 * Design reference: docs/design/screens/kemon_settings ("Reverse scroll
 * direction", "Natural two-finger scrolling").
 */
@Composable
fun SettingsScreen(onBack: () -> Unit = {}) {
    val context = LocalContext.current
    val store = remember { SharedPreferencesSettingsStore(context) }
    var invertScroll by remember { mutableStateOf(store.invertScroll) }
    val scope = rememberCoroutineScope()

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
                    text = stringResource(R.string.settings_title),
                    style = KemonTheme.typography.titleLarge,
                    color = KemonTheme.colors.onSurface,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(KemonDimens.GutterMd)) {
                Text(
                    text = stringResource(R.string.settings_touchpad_section),
                    style = KemonTheme.typography.labelMedium,
                    color = KemonTheme.colors.onPrimaryContainer,
                )
                KemonCard {
                    KemonToggle(
                        checked = invertScroll,
                        onCheckedChange = { inverted ->
                            invertScroll = inverted
                            store.invertScroll = inverted
                        },
                        variant = KemonToggleVariant.Description,
                        label = stringResource(R.string.settings_reverse_scroll),
                        description = stringResource(R.string.settings_reverse_scroll_desc),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // FR-11: paired-device management, the other half of the 1.0
            // settings subset — list, rename and revoke from this side too.
            PairedDevicesSection(scope)
        }
    }
}

/** The settings card surface: a white 24dp-radius card with a hairline. */
@Composable
private fun KemonCard(content: @Composable () -> Unit) {
    val colors = KemonTheme.colors
    androidx.compose.material3.Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(KemonDimens.CardCorner),
        color = colors.surfaceContainer,
        contentColor = colors.onSurface,
        border = androidx.compose.foundation.BorderStroke(1.dp, colors.outlineVariant),
    ) {
        androidx.compose.foundation.layout.Box(
            modifier = Modifier.padding(KemonDimens.GutterXl),
        ) {
            content()
        }
    }
}