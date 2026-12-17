package id.kemon.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import id.kemon.ui.theme.KemonDimens
import id.kemon.ui.theme.KemonTheme

/** Variants from the canonical toggle sticker sheet. */
enum class KemonToggleVariant { Standard, Label, Description }

/**
 * 56x32dp pill track with a 24dp thumb and a 48dp minimum touch target.
 * The track is lime only in the on state; off uses surface-container-highest.
 */
@Composable
fun KemonToggle(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    variant: KemonToggleVariant = KemonToggleVariant.Standard,
    label: String? = null,
    description: String? = null,
    enabled: Boolean = true,
) {
    val colors = KemonTheme.colors
    val type = KemonTheme.typography
    val trackColor = when {
        !enabled -> colors.surfaceContainer
        checked -> colors.primary
        else -> colors.surfaceContainerHighest
    }
    val thumbColor = when {
        !enabled -> colors.outline
        checked -> colors.onPrimary
        else -> colors.onSurfaceVariant
    }
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) KemonDimens.ToggleThumb else 0.dp,
        animationSpec = tween(durationMillis = 120, easing = FastOutSlowInEasing),
        label = "toggle-thumb",
    )

    val track: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .size(width = KemonDimens.ToggleTrackWidth, height = KemonDimens.ToggleTrackHeight)
                .clip(CircleShape)
                .background(trackColor)
                .padding(KemonDimens.GutterXs),
        ) {
            Box(
                modifier = Modifier
                    .offset(x = thumbOffset)
                    .size(KemonDimens.ToggleThumb)
                    .clip(CircleShape)
                    .background(thumbColor),
            )
        }
    }

    when (variant) {
        KemonToggleVariant.Standard -> Box(
            modifier = modifier
                .heightIn(min = KemonDimens.MinTouchTarget)
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = onCheckedChange,
                ),
            contentAlignment = Alignment.Center,
        ) {
            track()
        }

        KemonToggleVariant.Label -> Row(
            modifier = modifier
                .heightIn(min = KemonDimens.MinTouchTarget)
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = onCheckedChange,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (label != null) {
                Text(
                    text = label,
                    style = type.bodyLarge,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f),
                )
            }
            track()
        }

        KemonToggleVariant.Description -> Row(
            modifier = modifier
                .heightIn(min = 56.dp)
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = onCheckedChange,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = KemonDimens.GutterLg),
            ) {
                if (label != null) {
                    Text(text = label, style = type.bodyLarge, color = colors.onSurface)
                }
                if (description != null) {
                    Text(
                        text = description,
                        style = type.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            Box(modifier = Modifier.widthIn(min = KemonDimens.ToggleTrackWidth)) {
                track()
            }
        }
    }
}
