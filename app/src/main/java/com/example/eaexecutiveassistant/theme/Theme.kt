package com.example.eaexecutiveassistant.theme

import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val DarkColorScheme = darkColorScheme(
    primary = EASecondary,
    onPrimary = Color(0xFF001F24),
    primaryContainer = EAPrimaryVariant,
    onPrimaryContainer = Color(0xFFB2EBF2),
    secondary = EATertiary,
    onSecondary = Color(0xFF1A1200),
    secondaryContainer = Color(0xFF3D2C00),
    onSecondaryContainer = Color(0xFFFFE082),
    tertiary = Color(0xFFB39DDB),
    onTertiary = Color(0xFF1A0F3C),
    tertiaryContainer = Color(0xFF311B92),
    onTertiaryContainer = Color(0xFFEDE7F6),
    background = EADarkBackground,
    onBackground = EAOnDark,
    surface = EADarkSurface,
    onSurface = EAOnDark,
    surfaceVariant = EADarkSurfaceVariant,
    onSurfaceVariant = EAOnDarkMuted,
    error = EAError,
    outline = Color(0xFF30363D)
)

private val LightColorScheme = lightColorScheme(
    primary = EAPrimary,
    onPrimary = Color.White,
    primaryContainer = EALightSurfaceVariant,
    onPrimaryContainer = EAPrimary,
    secondary = EASecondaryVariant,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0F7FA),
    onSecondaryContainer = Color(0xFF006064),
    tertiary = Color(0xFF7C4DFF),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFEDE7F6),
    onTertiaryContainer = Color(0xFF311B92),
    background = EALightBackground,
    onBackground = EAOnLight,
    surface = EALightSurface,
    onSurface = EAOnLight,
    surfaceVariant = EALightSurfaceVariant,
    onSurfaceVariant = EAOnLightMuted,
    error = EAError,
    outline = Color(0xFFD0D7DE)
)

@Composable
fun EAExecutiveAssistantTheme(
    darkTheme: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? android.app.Activity)?.window
            window?.let {
                it.statusBarColor = android.graphics.Color.TRANSPARENT
                WindowCompat.getInsetsController(it, view).isAppearanceLightStatusBars = !darkTheme
            }
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = EATypography,
        content = content
    )
}
