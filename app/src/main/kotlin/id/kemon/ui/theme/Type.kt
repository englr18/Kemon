package id.kemon.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import id.kemon.R

/**
 * Fonts are bundled as resources — never fetched at runtime. All three files
 * are variable fonts, so each weight is an instance of the same resource with
 * an explicit `wght` axis value.
 */
@OptIn(ExperimentalTextApi::class)
private fun bundledFont(resId: Int, weight: FontWeight) = Font(
    resId = resId,
    weight = weight,
    variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)),
)

private val Quicksand = FontFamily(
    bundledFont(R.font.quicksand_variable, FontWeight.W600),
    bundledFont(R.font.quicksand_variable, FontWeight.W700),
)

private val Geist = FontFamily(
    bundledFont(R.font.geist_variable, FontWeight.W400),
    bundledFont(R.font.geist_variable, FontWeight.W500),
    bundledFont(R.font.geist_variable, FontWeight.W600),
    bundledFont(R.font.geist_variable, FontWeight.W700),
)

private val GeistMono = FontFamily(
    bundledFont(R.font.geist_mono_variable, FontWeight.W500),
    bundledFont(R.font.geist_mono_variable, FontWeight.W600),
)

/**
 * DESIGN.md type scale. Document px values are read as sp (and line heights
 * as sp) for Compose. Quicksand carries display/headline, Geist all UI text,
 * Geist Mono telemetry, ports and keycaps.
 */
data class KemonTypography(
    val displayLarge: TextStyle,
    val displayLargeMobile: TextStyle,
    val headlineLarge: TextStyle,
    val headlineMedium: TextStyle,
    val titleLarge: TextStyle,
    val titleMedium: TextStyle,
    val bodyLarge: TextStyle,
    val bodyMedium: TextStyle,
    val labelLarge: TextStyle,
    val labelMedium: TextStyle,
    val labelSmall: TextStyle,
    val monoLarge: TextStyle,
    val monoMedium: TextStyle,
    val monoSmall: TextStyle,
) {
    /** Mirror the shared styles into MaterialTheme so third-party M3 widgets match. */
    internal fun asMaterialTypography(): Typography = Typography(
        displayLarge = displayLarge,
        displayMedium = displayLargeMobile,
        displaySmall = headlineLarge,
        headlineLarge = headlineLarge,
        headlineMedium = headlineMedium,
        headlineSmall = headlineMedium,
        titleLarge = titleLarge,
        titleMedium = titleMedium,
        titleSmall = titleMedium,
        bodyLarge = bodyLarge,
        bodyMedium = bodyMedium,
        bodySmall = bodyMedium,
        labelLarge = labelLarge,
        labelMedium = labelMedium,
        labelSmall = labelSmall,
    )
}

val KemonType = KemonTypography(
    displayLarge = TextStyle(
        fontFamily = Quicksand,
        fontSize = 40.sp,
        fontWeight = FontWeight.W700,
        lineHeight = 48.sp,
        letterSpacing = (-0.5).sp,
    ),
    displayLargeMobile = TextStyle(
        fontFamily = Quicksand,
        fontSize = 30.sp,
        fontWeight = FontWeight.W700,
        lineHeight = 36.sp,
        letterSpacing = (-0.25).sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = Quicksand,
        fontSize = 28.sp,
        fontWeight = FontWeight.W700,
        lineHeight = 34.sp,
        letterSpacing = (-0.25).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = Quicksand,
        fontSize = 22.sp,
        fontWeight = FontWeight.W600,
        lineHeight = 28.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = Geist,
        fontSize = 18.sp,
        fontWeight = FontWeight.W600,
        lineHeight = 24.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = Geist,
        fontSize = 16.sp,
        fontWeight = FontWeight.W600,
        lineHeight = 22.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = Geist,
        fontSize = 16.sp,
        fontWeight = FontWeight.W400,
        lineHeight = 24.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = Geist,
        fontSize = 14.sp,
        fontWeight = FontWeight.W400,
        lineHeight = 20.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = Geist,
        fontSize = 14.sp,
        fontWeight = FontWeight.W600,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = Geist,
        fontSize = 12.sp,
        fontWeight = FontWeight.W600,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = Geist,
        fontSize = 11.sp,
        fontWeight = FontWeight.W500,
        lineHeight = 14.sp,
        letterSpacing = 0.25.sp,
    ),
    monoLarge = TextStyle(
        fontFamily = GeistMono,
        fontSize = 24.sp,
        fontWeight = FontWeight.W600,
        lineHeight = 32.sp,
        letterSpacing = 4.sp,
        fontFeatureSettings = "tnum",
    ),
    monoMedium = TextStyle(
        fontFamily = GeistMono,
        fontSize = 13.sp,
        fontWeight = FontWeight.W500,
        lineHeight = 18.sp,
        fontFeatureSettings = "tnum",
    ),
    monoSmall = TextStyle(
        fontFamily = GeistMono,
        fontSize = 11.sp,
        fontWeight = FontWeight.W500,
        lineHeight = 14.sp,
        letterSpacing = 0.1.sp,
        fontFeatureSettings = "tnum",
    ),
)
