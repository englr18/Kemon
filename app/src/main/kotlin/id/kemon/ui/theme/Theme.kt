package id.kemon.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf

/** Status lives beside the Material palette, never as a primary-colour alias. */
val LocalKemonStatusColors: ProvidableCompositionLocal<KemonStatusColors> =
    compositionLocalOf { KemonLightStatusColors }

val LocalKemonTypography: ProvidableCompositionLocal<KemonTypography> =
    compositionLocalOf { KemonType }

@Composable
fun KemonTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme: ColorScheme =
        if (darkTheme) SageLimeDarkColorScheme else SageLimeLightColorScheme
    val statusColors: KemonStatusColors =
        if (darkTheme) KemonDarkStatusColors else KemonLightStatusColors

    androidx.compose.runtime.CompositionLocalProvider(
        LocalKemonStatusColors provides statusColors,
        LocalKemonTypography provides KemonType,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = KemonType.asMaterialTypography(),
            shapes = KemonMaterialShapes,
            content = content,
        )
    }
}

object KemonTheme {
    val colors: ColorScheme
        @Composable get() = MaterialTheme.colorScheme

    val typography: KemonTypography
        @Composable get() = LocalKemonTypography.current

    val statusColors: KemonStatusColors
        @Composable get() = LocalKemonStatusColors.current
}
