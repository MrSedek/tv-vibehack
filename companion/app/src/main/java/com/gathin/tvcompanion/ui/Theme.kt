package com.gathin.tvcompanion.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import com.gathin.tvcompanion.R

// The launcher's look: black, near-black surfaces, white, hairline lines, Manrope. No dynamic color.

private val Black = Color(0xFF000000)
private val Surface = Color(0xFF141416)
private val White = Color(0xFFFFFFFF)
private val Line = Color(0x1FFFFFFF)
private val Dim = Color(0xB3FFFFFF)

private val Colors = darkColorScheme(
    primary = White,
    onPrimary = Black,
    primaryContainer = Surface,
    onPrimaryContainer = White,
    secondary = White,
    onSecondary = Black,
    secondaryContainer = Surface,
    onSecondaryContainer = White,
    background = Black,
    onBackground = White,
    surface = Black,
    onSurface = White,
    surfaceVariant = Surface,
    onSurfaceVariant = Dim,
    surfaceContainerLowest = Black,
    surfaceContainerLow = Surface,
    surfaceContainer = Surface,
    surfaceContainerHigh = Surface,
    surfaceContainerHighest = Surface,
    outline = Line,
    outlineVariant = Line,
)

/** manrope.ttf is a variable font: one file, a weight axis. */
private fun manrope(weight: FontWeight) =
    Font(R.font.manrope, weight, variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))

private val Manrope = FontFamily(
    manrope(FontWeight.Normal),
    manrope(FontWeight.Medium),
    manrope(FontWeight.SemiBold),
    manrope(FontWeight.Bold),
)

private fun TextStyle.manrope() = copy(fontFamily = Manrope)

private val Type = Typography().run {
    Typography(
        displayLarge = displayLarge.manrope(),
        displayMedium = displayMedium.manrope(),
        displaySmall = displaySmall.manrope(),
        headlineLarge = headlineLarge.manrope(),
        headlineMedium = headlineMedium.manrope(),
        headlineSmall = headlineSmall.manrope(),
        titleLarge = titleLarge.manrope(),
        titleMedium = titleMedium.manrope(),
        titleSmall = titleSmall.manrope(),
        bodyLarge = bodyLarge.manrope(),
        bodyMedium = bodyMedium.manrope(),
        bodySmall = bodySmall.manrope(),
        labelLarge = labelLarge.manrope(),
        labelMedium = labelMedium.manrope(),
        labelSmall = labelSmall.manrope(),
    )
}

@Composable
fun CompanionTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = Colors, typography = Type, content = content)
