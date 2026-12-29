package io.emansec.hex.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import io.emansec.hex.R

/**
 * Neutral untinted dark obsidian palette paired with Hex's signature indigo accent.
 * Follows tonal surface separation over heavy borders and crisp neutral ink contrast.
 */
object HexPalette {
    val CanvasVoid = Color(0xFF0A0A0B)
    val Surface1 = Color(0xFF131316)
    val Surface2 = Color(0xFF1B1B1F)
    val Surface3 = Color(0xFF26262B)
    val GlassObsidian = Color(0xF2141417)
    val GlassObsidianDeep = Color(0xFA0D0D10)

    val Hairline = Color(0x14FFFFFF)
    val HairlineStrong = Color(0x24FFFFFF)
    val SpecularTop = Color(0x26FFFFFF)

    val InkPrimary = Color(0xFFF4F4F5)
    val InkMuted = Color(0xFFA1A1AA)
    val InkSubtle = Color(0xFF71717A)
    val InkDisabled = Color(0xFF52525B)

    val AccentPrimary = Color(0xFF6E7BF2)
    val AccentBright = Color(0xFF9AA4FF)
    val AccentWash = Color(0x1F6E7BF2)

    val VioletPolish = Color(0xFFA78BFA)

    val EmeraldInjected = Color(0xFF34D399)
    val EmeraldBorder = Color(0x5234D399)
    val EmeraldWash = Color(0x1A34D399)

    val AmberClipboard = Color(0xFFFBBF24)
    val AmberBorder = Color(0x52FBBF24)
    val AmberWash = Color(0x1AFBBF24)

    val CrimsonCancel = Color(0xFFFB7185)
    val CrimsonBorder = Color(0x59FB7185)
    val CrimsonWash = Color(0x1FFB7185)
}

@OptIn(ExperimentalTextApi::class)
val InterVariableFamily = FontFamily(
    Font(
        resId = R.font.inter_variable,
        weight = FontWeight.Normal,
        variationSettings = FontVariation.Settings(
            FontVariation.weight(400),
            FontVariation.opticalSizing(14.sp)
        )
    ),
    Font(
        resId = R.font.inter_variable,
        weight = FontWeight.Medium,
        variationSettings = FontVariation.Settings(
            FontVariation.weight(500),
            FontVariation.opticalSizing(14.sp)
        )
    ),
    Font(
        resId = R.font.inter_variable,
        weight = FontWeight.SemiBold,
        variationSettings = FontVariation.Settings(
            FontVariation.weight(600),
            FontVariation.opticalSizing(16.sp)
        )
    ),
    Font(
        resId = R.font.inter_variable,
        weight = FontWeight.Bold,
        variationSettings = FontVariation.Settings(
            FontVariation.weight(700),
            FontVariation.opticalSizing(20.sp)
        )
    )
)

object HexType {
    /** Inter Variable with tabular numerals for timers and durations (no decorative monospace). */
    val TabularNumeric = TextStyle(
        fontFamily = InterVariableFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = (-0.01).sp,
        fontFeatureSettings = "tnum, cv01"
    )

    /** Calm sentence-case section label (replaces noisy all-caps eyebrows). */
    val SectionTitle = TextStyle(
        fontFamily = InterVariableFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = (-0.05).sp
    )
}

private val HexDarkColorScheme = darkColorScheme(
    primary = HexPalette.AccentPrimary,
    onPrimary = HexPalette.InkPrimary,
    secondary = HexPalette.AccentBright,
    onSecondary = HexPalette.CanvasVoid,
    tertiary = HexPalette.EmeraldInjected,
    background = HexPalette.CanvasVoid,
    onBackground = HexPalette.InkPrimary,
    surface = HexPalette.Surface1,
    onSurface = HexPalette.InkPrimary,
    surfaceVariant = HexPalette.Surface2,
    onSurfaceVariant = HexPalette.InkMuted,
    outline = HexPalette.Hairline,
    outlineVariant = HexPalette.HairlineStrong,
    error = HexPalette.CrimsonCancel
)

private val HexTypography = Typography(
    headlineMedium = TextStyle(
        fontFamily = InterVariableFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.5).sp
    ),
    titleLarge = TextStyle(
        fontFamily = InterVariableFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp,
        lineHeight = 25.sp,
        letterSpacing = (-0.35).sp
    ),
    titleMedium = TextStyle(
        fontFamily = InterVariableFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.5.sp,
        lineHeight = 21.sp,
        letterSpacing = (-0.2).sp
    ),
    titleSmall = TextStyle(
        fontFamily = InterVariableFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 19.sp,
        letterSpacing = (-0.1).sp
    ),
    bodyLarge = TextStyle(
        fontFamily = InterVariableFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.1).sp
    ),
    bodyMedium = TextStyle(
        fontFamily = InterVariableFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 13.5.sp,
        lineHeight = 19.5.sp,
        letterSpacing = (-0.05).sp
    ),
    bodySmall = TextStyle(
        fontFamily = InterVariableFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.5.sp,
        lineHeight = 17.5.sp,
        letterSpacing = 0.sp
    ),
    labelLarge = TextStyle(
        fontFamily = InterVariableFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 13.5.sp,
        lineHeight = 18.sp,
        letterSpacing = (-0.1).sp
    ),
    labelMedium = TextStyle(
        fontFamily = InterVariableFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.sp
    ),
    labelSmall = TextStyle(
        fontFamily = InterVariableFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.sp
    )
)

@Composable
fun HexTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = HexDarkColorScheme,
        typography = HexTypography,
        content = content
    )
}
