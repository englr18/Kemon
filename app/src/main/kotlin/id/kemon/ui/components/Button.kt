package id.kemon.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import id.kemon.ui.theme.KemonDimens
import id.kemon.ui.theme.KemonTheme

/** Variants from the canonical button sticker sheet. */
enum class KemonButtonVariant {
    Primary,
    Secondary,
    Disabled,
    WithIcon,
}

/**
 * Pill button, minimum 48dp tall. Primary lime is reserved for the screen's
 * main action; secondary and with-icon use tonal containers.
 */
@Composable
fun KemonButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: KemonButtonVariant = KemonButtonVariant.Primary,
    enabled: Boolean = true,
    leadingIcon: (@Composable () -> Unit)? = null,
) {
    val colors = KemonTheme.colors
    val type = KemonTheme.typography
    val container = when (variant) {
        KemonButtonVariant.Primary -> colors.primary
        KemonButtonVariant.Secondary -> colors.surfaceContainerHigh
        KemonButtonVariant.Disabled -> colors.surfaceContainer
        KemonButtonVariant.WithIcon -> colors.secondaryContainer
    }
    val content = when (variant) {
        KemonButtonVariant.Primary -> colors.onPrimary
        KemonButtonVariant.Disabled -> colors.outline
        else -> colors.onSurface
    }

    Button(
        onClick = onClick,
        modifier = modifier
            .heightIn(min = KemonDimens.MinTouchTarget)
            .alpha(if (enabled && variant != KemonButtonVariant.Disabled) 1f else 0.6f),
        enabled = enabled && variant != KemonButtonVariant.Disabled,
        shape = KemonDimens.Pill,
        colors = ButtonDefaults.buttonColors(
            containerColor = container,
            contentColor = content,
            disabledContainerColor = colors.surfaceContainer,
            disabledContentColor = colors.outline,
        ),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        elevation = ButtonDefaults.buttonElevation(
            defaultElevation = 0.dp,
            pressedElevation = 0.dp,
        ),
    ) {
        if (leadingIcon != null) {
            leadingIcon()
            Spacer(Modifier.width(KemonDimens.GutterSm))
        }
        Text(text = text, style = type.labelLarge)
    }
}

/** Icon-only 48dp pill for top-bar actions and quick utilities. */
@Composable
fun KemonIconButton(
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = KemonTheme.colors
    IconButton(
        onClick = onClick,
        modifier = modifier
            .size(KemonDimens.MinTouchTarget)
            .background(
                if (enabled) colors.surfaceContainerHigh else colors.surfaceContainer,
                KemonDimens.Pill,
            ),
        enabled = enabled,
    ) {
        icon()
    }
}
