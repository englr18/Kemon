package id.kemon.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color

/**
 * Connection status is deliberately kept outside [ColorScheme]: lime is the
 * universal primary CTA accent and must never double as a status colour.
 * These three tokens are shared by light and dark themes.
 */
data class KemonStatusColors(
    val connected: Color = Color(0xFF2EAD4B),
    val reconnecting: Color = Color(0xFFFFD11A),
    val disconnected: Color = Color(0xFFD03238),
)

val KemonLightStatusColors = KemonStatusColors()
val KemonDarkStatusColors = KemonStatusColors()

/** Sage & Lime light palette, transcribed from DESIGN.md. */
internal val SageLimeLightColorScheme = ColorScheme(
    primary = Color(0xFF9FE870),
    onPrimary = Color(0xFF163300),
    primaryContainer = Color(0xFFE2F6D5),
    onPrimaryContainer = Color(0xFF163300),
    inversePrimary = Color(0xFF9FE870),
    secondary = Color(0xFF454745),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD9DDD6),
    onSecondaryContainer = Color(0xFF0E0F0C),
    tertiary = Color(0xFF054D28),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFC5EDAB),
    onTertiaryContainer = Color(0xFF163300),
    background = Color(0xFFE8EBE6),
    onBackground = Color(0xFF0E0F0C),
    surface = Color(0xFFE8EBE6),
    onSurface = Color(0xFF0E0F0C),
    surfaceVariant = Color(0xFFDFE3DC),
    onSurfaceVariant = Color(0xFF454745),
    surfaceTint = Color(0xFF9FE870),
    inverseSurface = Color(0xFF0E0F0C),
    inverseOnSurface = Color(0xFFE8EBE6),
    error = Color(0xFFD03238),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFADBD8),
    onErrorContainer = Color(0xFFA7000D),
    outline = Color(0xFF6E706D),
    outlineVariant = Color(0xFFD4D8D0),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFD5D9D2),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFDFE3DC),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFE2E6DF),
    surfaceContainerHighest = Color(0xFFD4D8D0),
    // Fixed roles are not named in DESIGN.md; derive them from the related containers.
    primaryFixed = Color(0xFFE2F6D5),
    primaryFixedDim = Color(0xFF9FE870),
    onPrimaryFixed = Color(0xFF163300),
    onPrimaryFixedVariant = Color(0xFF054D28),
    secondaryFixed = Color(0xFFD9DDD6),
    secondaryFixedDim = Color(0xFF454745),
    onSecondaryFixed = Color(0xFF0E0F0C),
    onSecondaryFixedVariant = Color(0xFFFFFFFF),
    tertiaryFixed = Color(0xFFC5EDAB),
    tertiaryFixedDim = Color(0xFF054D28),
    onTertiaryFixed = Color(0xFF163300),
    onTertiaryFixedVariant = Color(0xFFC5EDAB),
)

/** Sage & Lime dark palette, transcribed from DESIGN.md. */
internal val SageLimeDarkColorScheme = ColorScheme(
    primary = Color(0xFF9FE870),
    onPrimary = Color(0xFF163300),
    primaryContainer = Color(0xFF163300),
    onPrimaryContainer = Color(0xFF9FE870),
    inversePrimary = Color(0xFF2EAD4B),
    secondary = Color(0xFFB4B9B0),
    onSecondary = Color(0xFF181A15),
    secondaryContainer = Color(0xFF262922),
    onSecondaryContainer = Color(0xFFE8EBE6),
    tertiary = Color(0xFF7CE095),
    onTertiary = Color(0xFF054D28),
    tertiaryContainer = Color(0xFF054D28),
    onTertiaryContainer = Color(0xFFC5EDAB),
    background = Color(0xFF0E0F0C),
    onBackground = Color(0xFFE8EBE6),
    surface = Color(0xFF0E0F0C),
    onSurface = Color(0xFFE8EBE6),
    surfaceVariant = Color(0xFF22251E),
    onSurfaceVariant = Color(0xFFB4B9B0),
    surfaceTint = Color(0xFF9FE870),
    inverseSurface = Color(0xFFE8EBE6),
    inverseOnSurface = Color(0xFF0E0F0C),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF320707),
    onErrorContainer = Color(0xFFFADBD8),
    outline = Color(0xFF868685),
    outlineVariant = Color(0xFF2E3229),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF22251E),
    surfaceDim = Color(0xFF0E0F0C),
    surfaceContainerLowest = Color(0xFF080907),
    surfaceContainerLow = Color(0xFF121410),
    surfaceContainer = Color(0xFF181A15),
    surfaceContainerHigh = Color(0xFF22251E),
    surfaceContainerHighest = Color(0xFF2D3128),
    primaryFixed = Color(0xFF163300),
    primaryFixedDim = Color(0xFF054D28),
    onPrimaryFixed = Color(0xFF9FE870),
    onPrimaryFixedVariant = Color(0xFFC5EDAB),
    secondaryFixed = Color(0xFF262922),
    secondaryFixedDim = Color(0xFF181A15),
    onSecondaryFixed = Color(0xFFE8EBE6),
    onSecondaryFixedVariant = Color(0xFFB4B9B0),
    tertiaryFixed = Color(0xFF054D28),
    tertiaryFixedDim = Color(0xFF163300),
    onTertiaryFixed = Color(0xFFC5EDAB),
    onTertiaryFixedVariant = Color(0xFF7CE095),
)
