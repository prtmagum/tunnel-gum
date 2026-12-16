package com.tunnelgum.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.tunnelgum.app.domain.model.ThemeMode

private val LightColorScheme =
    lightColorScheme(
        primary = BluePrimaryLight,
        onPrimary = BlueOnPrimaryLight,
        primaryContainer = BluePrimaryContainerLight,
        onPrimaryContainer = BlueOnPrimaryContainerLight,
        secondary = BlueSecondaryLight,
        onSecondary = BlueOnSecondaryLight,
        secondaryContainer = BlueSecondaryContainerLight,
        onSecondaryContainer = BlueOnSecondaryContainerLight,
        tertiary = BlueTertiaryLight,
        onTertiary = BlueOnTertiaryLight,
        tertiaryContainer = BlueTertiaryContainerLight,
        onTertiaryContainer = BlueOnTertiaryContainerLight,
        background = LightBackground,
        onBackground = LightOnSurface,
        surface = LightSurface,
        onSurface = LightOnSurface,
        surfaceVariant = LightSurfaceVariant,
        onSurfaceVariant = LightOnSurfaceVariant,
        outline = LightOutline,
        outlineVariant = LightOutlineVariant,
        error = StatusError,
        errorContainer = StatusErrorContainerLight,
    )

private val DarkColorScheme =
    darkColorScheme(
        primary = BluePrimaryDark,
        onPrimary = BlueOnPrimaryDark,
        primaryContainer = BluePrimaryContainerDark,
        onPrimaryContainer = BlueOnPrimaryContainerDark,
        secondary = BlueSecondaryDark,
        onSecondary = BlueOnSecondaryDark,
        secondaryContainer = BlueSecondaryContainerDark,
        onSecondaryContainer = BlueOnSecondaryContainerDark,
        tertiary = BlueTertiaryDark,
        onTertiary = BlueOnTertiaryDark,
        tertiaryContainer = BlueTertiaryContainerDark,
        onTertiaryContainer = BlueOnTertiaryContainerDark,
        background = DarkBackground,
        onBackground = DarkOnSurface,
        surface = DarkSurface,
        onSurface = DarkOnSurface,
        surfaceVariant = DarkSurfaceVariant,
        onSurfaceVariant = DarkOnSurfaceVariant,
        outline = DarkOutline,
        outlineVariant = DarkOutlineVariant,
        error = StatusError,
        errorContainer = StatusErrorContainerDark,
    )

@Composable
fun TunnelGumTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val darkTheme =
        when (themeMode) {
            ThemeMode.SYSTEM -> isSystemInDarkTheme()
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
        }

    val colorScheme =
        when {
            dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                val context = LocalContext.current
                if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            }
            darkTheme -> DarkColorScheme
            else -> LightColorScheme
        }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = TunnelGumTypography,
        content = content,
    )
}
