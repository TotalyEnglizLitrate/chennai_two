package app.chennaitwo.android.ui

import android.app.Activity
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/** Base16 Tokyo Night, the same palette as the website's style.css (b00 ... b0F). */
private class Base16(
    val b00: Color, val b01: Color, val b02: Color, val b03: Color, val b04: Color, val b05: Color,
    val b0B: Color, val b0D: Color, val b0E: Color, val b0F: Color,
)

private fun c(hex: Long) = Color(0xFF000000 or hex)

private val Light = Base16(
    b00 = c(0xD5D6DB), b01 = c(0xCBCCD1), b02 = c(0xDFE0E5), b03 = c(0x9699A3), b04 = c(0x4C505E), b05 = c(0x343B59),
    b0B = c(0x485E30), b0D = c(0x34548A), b0E = c(0x5A4A78), b0F = c(0x8C4351),
)
private val Dark = Base16(
    b00 = c(0x1A1B26), b01 = c(0x16161E), b02 = c(0x2F3549), b03 = c(0x444B6A), b04 = c(0x787C99), b05 = c(0xA9B1D6),
    b0B = c(0x9ECE6A), b0D = c(0x2AC3DE), b0E = c(0xBB9AF7), b0F = c(0xF7768E),
)

/** The website's CSS variables that Material has no slot for. */
class Tokens(
    val bg: Color,      // --bg: page / panel background
    val surface: Color, // --surface: cards, inputs
    val brand: Color,   // --brand: top bar
    val line: Color,    // --line: card borders
    val muted: Color,
    val inkSoft: Color,
    val border: Color,  // --b03: input / button borders
    val green: Color,
    val red: Color,
    val accent: Color,
    val dark: Boolean,
)

val LocalTokens = staticCompositionLocalOf<Tokens> { error("ChennaiTheme missing") }

private fun scheme(p: Base16, dark: Boolean): ColorScheme {
    val muted = lerp(p.b00, p.b05, 0.65f)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = p.b0D, onPrimary = p.b00,
        secondary = p.b0E, onSecondary = p.b00,
        tertiary = p.b0B, onTertiary = p.b00,
        error = p.b0F, onError = p.b00,
        background = p.b01, onBackground = p.b05,
        surface = p.b00, onSurface = p.b05,
        surfaceVariant = p.b02, onSurfaceVariant = muted,
        surfaceTint = p.b0D,
        surfaceContainerLowest = p.b00, surfaceContainerLow = p.b00, surfaceContainer = p.b00,
        surfaceContainerHigh = p.b02, surfaceContainerHighest = p.b02,
        outline = p.b03, outlineVariant = p.b02,
        primaryContainer = p.b02, onPrimaryContainer = p.b05,
        secondaryContainer = p.b02, onSecondaryContainer = p.b05,
        inverseSurface = p.b05, inverseOnSurface = p.b00,
        scrim = Color(0xFF11111B),
    )
}

private val type = Typography().run {
    copy(
        titleLarge = titleLarge.copy(fontSize = 20.sp, fontWeight = FontWeight.Bold),
        titleMedium = titleMedium.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold),
        titleSmall = titleSmall.copy(fontSize = 14.sp, fontWeight = FontWeight.Bold),
        bodyLarge = bodyLarge.copy(fontSize = 15.sp),
        bodyMedium = bodyMedium.copy(fontSize = 14.sp),
        bodySmall = bodySmall.copy(fontSize = 13.sp),
        labelLarge = labelLarge.copy(fontSize = 14.sp),
        labelMedium = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
        labelSmall = labelSmall.copy(fontSize = 12.sp),
    )
}

@Composable
fun ChennaiTheme(dark: Boolean, content: @Composable () -> Unit) {
    val p = if (dark) Dark else Light
    val tokens = Tokens(
        bg = p.b01, surface = p.b00, brand = p.b02, line = p.b02,
        muted = lerp(p.b00, p.b05, 0.65f), inkSoft = lerp(p.b00, p.b05, 0.85f),
        border = p.b03, green = p.b0B, red = p.b0F, accent = p.b0E, dark = dark,
    )
    // The top bar is --brand: make the status-bar icons contrast with it, whatever the system theme is.
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
        }
    }
    CompositionLocalProvider(LocalTokens provides tokens) {
        MaterialTheme(colorScheme = scheme(p, dark), typography = type, content = content)
    }
}
