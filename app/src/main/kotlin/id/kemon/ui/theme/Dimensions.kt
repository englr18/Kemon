package id.kemon.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/** 4px / 8px rhythm and the tactile sizing rules from DESIGN.md (px read as dp). */
object KemonDimens {
    val GutterXs = 4.dp
    val GutterSm = 8.dp
    val GutterMd = 12.dp
    val GutterLg = 16.dp
    val GutterXl = 20.dp
    val PageMargin = 20.dp
    val Section = 24.dp

    val MinTouchTarget = 48.dp
    val CardCorner = 24.dp
    val ControlCorner = 12.dp
    val Pill = CircleShape

    val IconTileSmall = 40.dp
    val IconTile = 44.dp
    val IconTileLarge = 48.dp

    val StatusDot = 8.dp
    val PresenceDot = 10.dp

    val ToggleTrackWidth = 56.dp
    val ToggleTrackHeight = 32.dp
    val ToggleThumb = 24.dp
}

/** MaterialTheme's own shapes, aligned with the Sage & Lime radii. */
val KemonMaterialShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp),
)
