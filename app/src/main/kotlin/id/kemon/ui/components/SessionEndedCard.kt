package id.kemon.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import id.kemon.R
import id.kemon.session.DisconnectedReason
import id.kemon.session.RevokedPairingRoute
import id.kemon.ui.theme.KemonDimens
import id.kemon.ui.theme.KemonTheme

/**
 * Issue #24 (UX-SPEC section 2, Q3/Q21): the Disconnected detail shared by
 * Touchpad and Devices — preempted names that another device connected;
 * revoked shows Pairing removed + Pair again instead of plain Connect.
 * The badge label stays the short "Disconnected"; this sits outside it.
 */
@Composable
fun KemonDisconnectedDetail(
    reason: DisconnectedReason,
    revokedRoute: RevokedPairingRoute?,
    onPairAgain: (RevokedPairingRoute) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = KemonTheme.colors
    val type = KemonTheme.typography
    when (reason) {
        DisconnectedReason.Preempted -> KemonCard(
            variant = KemonCardVariant.Elevated,
            modifier = modifier,
        ) {
            Text(
                text = stringResource(R.string.session_reason_preempted),
                style = type.bodyMedium,
                color = colors.onSurface,
            )
        }
        DisconnectedReason.Revoked -> KemonCard(
            variant = KemonCardVariant.Elevated,
            modifier = modifier,
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(KemonDimens.GutterMd),
            ) {
                Text(
                    text = stringResource(R.string.session_pairing_removed),
                    style = type.titleMedium,
                    color = colors.error,
                )
                if (revokedRoute != null) {
                    KemonButton(
                        text = stringResource(R.string.session_pair_again),
                        onClick = { onPairAgain(revokedRoute) },
                        variant = KemonButtonVariant.Secondary,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}
