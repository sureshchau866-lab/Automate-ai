package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val StudioDarkColorScheme = darkColorScheme(
    primary = ElectricIndigo,
    onPrimary = OnElectricIndigo,
    primaryContainer = ElectricIndigoContainer,
    onPrimaryContainer = InkPrimary,
    secondary = StudioAmber,
    onSecondary = OnStudioAmber,
    secondaryContainer = StudioAmberContainer,
    onSecondaryContainer = StudioAmber,
    tertiary = MintSync,
    onTertiary = ObsidianBg,
    tertiaryContainer = MintSyncContainer,
    onTertiaryContainer = MintSync,
    background = ObsidianBg,
    onBackground = InkPrimary,
    surface = ObsidianSurface,
    onSurface = InkPrimary,
    surfaceVariant = ObsidianSurfaceHigh,
    onSurfaceVariant = InkSecondary,
    surfaceContainerHigh = ObsidianSurfaceHigh,
    surfaceContainerHighest = ObsidianSurfaceHighest,
    outline = ObsidianOutline,
    outlineVariant = ObsidianOutlineVariant,
    error = CoralError,
    onError = ObsidianBg,
    errorContainer = CoralErrorContainer,
    onErrorContainer = CoralError
)

private val StudioLightColorScheme = lightColorScheme(
    primary = PaperIndigo,
    onPrimary = PaperSurface,
    primaryContainer = PaperIndigoContainer,
    onPrimaryContainer = PaperInkPrimary,
    secondary = PaperAmber,
    onSecondary = PaperSurface,
    secondaryContainer = PaperAmberContainer,
    onSecondaryContainer = PaperInkPrimary,
    tertiary = MintSync,
    onTertiary = PaperInkPrimary,
    background = PaperBg,
    onBackground = PaperInkPrimary,
    surface = PaperSurface,
    onSurface = PaperInkPrimary,
    surfaceVariant = PaperSurfaceHigh,
    onSurfaceVariant = PaperInkSecondary,
    outline = PaperOutline,
    error = CoralError,
    onError = PaperSurface
)

val StudioShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun AutoDraftTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) StudioDarkColorScheme else StudioLightColorScheme
    MaterialTheme(
        colorScheme = colorScheme,
        typography = AppTypography,
        shapes = StudioShapes,
        content = content
    )
}
