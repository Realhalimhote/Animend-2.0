package com.example.ui.theme

import android.app.Activity
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

private val AniMendColorScheme = darkColorScheme(
    primary = RestrainedCrimson,
    onPrimary = WarmOffWhite,
    primaryContainer = CrimsonContainer,
    onPrimaryContainer = WarmOffWhite,
    secondary = WarmOffWhite,
    onSecondary = CharcoalBackground,
    secondaryContainer = CharcoalSurfaceElevated,
    onSecondaryContainer = WarmOffWhite,
    tertiary = MutedGrey,
    onTertiary = CharcoalBackground,
    background = CharcoalBackground,
    onBackground = WarmOffWhite,
    surface = CharcoalSurface,
    onSurface = WarmOffWhite,
    surfaceVariant = CharcoalSurfaceElevated,
    onSurfaceVariant = MutedGrey,
    surfaceContainerLowest = CharcoalBackground,
    surfaceContainerLow = CharcoalSurface,
    surfaceContainer = CharcoalSurface,
    surfaceContainerHigh = CharcoalSurfaceElevated,
    surfaceContainerHighest = CharcoalSurfaceElevated,
    outline = SubtleBorder,
    outlineVariant = SubtleBorder,
    error = ErrorCrimson,
    onError = CharcoalBackground
)

val AniMendShapes = Shapes(
    extraSmall = RoundedCornerShape(0.dp),
    small = RoundedCornerShape(2.dp),
    medium = RoundedCornerShape(2.dp),
    large = RoundedCornerShape(2.dp),
    extraLarge = RoundedCornerShape(4.dp)
)

@Composable
fun AniMendTheme(
    content: @Composable () -> Unit
) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = false
                controller.isAppearanceLightNavigationBars = false
            }
        }
    }

    MaterialTheme(
        colorScheme = AniMendColorScheme,
        typography = AniMendTypography,
        shapes = AniMendShapes,
        content = content
    )
}
