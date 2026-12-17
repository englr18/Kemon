package id.kemon.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import id.kemon.ui.theme.KemonDimens
import id.kemon.ui.theme.KemonTheme

/** Variants from the canonical card sticker sheet. */
enum class KemonCardVariant { Elevated, Action, Interactive }

/**
 * 24dp-radius tonal card with a hairline outline. Elevation comes from surface
 * contrast, not a drop shadow. Interactive cards are a single 48dp+ tap target.
 */
@Composable
fun KemonCard(
    modifier: Modifier = Modifier,
    variant: KemonCardVariant = KemonCardVariant.Elevated,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = KemonTheme.colors
    val shape = RoundedCornerShape(KemonDimens.CardCorner)
    val container = when (variant) {
        KemonCardVariant.Elevated -> colors.surfaceContainerLow
        KemonCardVariant.Action, KemonCardVariant.Interactive -> colors.surfaceContainer
    }
    val border = BorderStroke(1.dp, colors.outlineVariant)
    val padding = if (variant == KemonCardVariant.Elevated) {
        KemonDimens.GutterLg
    } else {
        KemonDimens.GutterXl
    }
    val gap = if (variant == KemonCardVariant.Elevated) {
        KemonDimens.GutterMd
    } else {
        KemonDimens.GutterLg
    }
    val cardContent: @Composable () -> Unit = {
        Column(
            modifier = Modifier.padding(padding),
            verticalArrangement = Arrangement.spacedBy(gap),
            content = content,
        )
    }

    if (variant == KemonCardVariant.Interactive && onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier
                .fillMaxWidth()
                .heightIn(min = KemonDimens.MinTouchTarget),
            shape = shape,
            color = container,
            contentColor = colors.onSurface,
            border = border,
            content = cardContent,
        )
    } else {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            color = container,
            contentColor = colors.onSurface,
            border = border,
            content = cardContent,
        )
    }
}

/** 12dp-rounded icon tile used at the start of device cards. */
@Composable
fun KemonIconTile(
    modifier: Modifier = Modifier,
    size: Dp = KemonDimens.IconTile,
    containerColor: Color = KemonTheme.colors.surfaceContainerHigh,
    contentColor: Color = KemonTheme.colors.onSurfaceVariant,
    icon: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(KemonDimens.ControlCorner))
            .background(containerColor),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            icon()
        }
    }
}
