package id.kemon.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.kemon.ui.theme.KemonDimens
import id.kemon.ui.theme.KemonTheme

/** Variants from the canonical badge sticker sheet. */
enum class KemonBadgeVariant { Dot, Success, Warning, Error }

/** The three connection states; each maps to its own semantic colour token. */
enum class KemonConnectionStatus { Connected, Reconnecting, Disconnected }

@Composable
private fun statusColor(status: KemonConnectionStatus) = when (status) {
    KemonConnectionStatus.Connected -> KemonTheme.statusColors.connected
    KemonConnectionStatus.Reconnecting -> KemonTheme.statusColors.reconnecting
    KemonConnectionStatus.Disconnected -> KemonTheme.statusColors.disconnected
}

private fun KemonBadgeVariant.status() = when (this) {
    KemonBadgeVariant.Dot, KemonBadgeVariant.Success -> KemonConnectionStatus.Connected
    KemonBadgeVariant.Warning -> KemonConnectionStatus.Reconnecting
    KemonBadgeVariant.Error -> KemonConnectionStatus.Disconnected
}

/**
 * Status pill or compact presence dot. Success/warning use a tonal container;
 * error uses the error container from DESIGN.md. The dot itself always uses a
 * status token, never [androidx.compose.material3.MaterialTheme.colorScheme.primary].
 */
@Composable
fun KemonBadge(
    variant: KemonBadgeVariant,
    label: String? = null,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    status: KemonConnectionStatus? = null,
) {
    val colors = KemonTheme.colors
    val type = KemonTheme.typography
    val dotColor = statusColor(status ?: variant.status())

    if (variant == KemonBadgeVariant.Dot) {
        Box(
            modifier = modifier
                .size(KemonDimens.PresenceDot)
                .background(dotColor, CircleShape)
                .semantics(mergeDescendants = true) {
                    if (contentDescription != null) this.contentDescription = contentDescription
                },
        )
        return
    }

    val container = if (variant == KemonBadgeVariant.Error) {
        colors.errorContainer
    } else {
        colors.surfaceContainerHigh
    }
    val content = if (variant == KemonBadgeVariant.Error) {
        colors.onErrorContainer
    } else {
        colors.onSurface
    }

    Row(
        modifier = modifier
            .heightIn(min = 28.dp)
            .background(container, CircleShape)
            .padding(horizontal = KemonDimens.GutterMd, vertical = KemonDimens.GutterSm / 2)
            .semantics(mergeDescendants = true) {
                if (contentDescription != null) this.contentDescription = contentDescription
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(KemonDimens.StatusDot)
                .background(dotColor, CircleShape),
        )
        if (label != null) {
            Spacer(Modifier.width(KemonDimens.GutterSm))
            // UX-SPEC section 2 (Q3): the badge carries a short single-line
            // label only; detail text lives elsewhere and must never squeeze
            // or wrap the badge.
            Text(
                text = label,
                style = type.labelMedium,
                color = content,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Convenience wrapper for a connection status label. */
@Composable
fun KemonStatusBadge(
    status: KemonConnectionStatus,
    label: String,
    modifier: Modifier = Modifier,
) {
    val variant = when (status) {
        KemonConnectionStatus.Connected -> KemonBadgeVariant.Success
        KemonConnectionStatus.Reconnecting -> KemonBadgeVariant.Warning
        KemonConnectionStatus.Disconnected -> KemonBadgeVariant.Error
    }
    KemonBadge(
        variant = variant,
        label = label,
        modifier = modifier,
        contentDescription = label,
    )
}

/** Compact online dot shown next to a device name. */
@Composable
fun KemonPresenceDot(
    status: KemonConnectionStatus,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    KemonBadge(
        variant = KemonBadgeVariant.Dot,
        modifier = modifier,
        contentDescription = contentDescription,
        status = status,
    )
}
