package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private val DarkColorScheme = darkColorScheme(
    primary = SakuraPrimaryDark,
    onPrimary = OnSakuraDark,
    primaryContainer = SakuraContainerDark,
    onPrimaryContainer = OnSakuraContainerDark,
    secondary = LilacSecondaryDark,
    onSecondary = OnLilacDark,
    secondaryContainer = LilacContainerDark,
    onSecondaryContainer = OnLilacContainerDark,
    tertiary = PeachTertiaryDark,
    onTertiary = OnPeachDark,
    tertiaryContainer = PeachContainerDark,
    onTertiaryContainer = OnPeachContainerDark,
    error = ErrorDark,
    onError = OnErrorDark,
    errorContainer = ErrorContainerDark,
    onErrorContainer = OnErrorContainerDark,
    background = BackgroundDark,
    onBackground = OnSurfaceDark,
    surface = SurfaceDark,
    onSurface = OnSurfaceDark,
    surfaceVariant = SurfaceVariantDark,
    onSurfaceVariant = OnSurfaceVariantDark,
    outline = OutlineDark
)

private val LightColorScheme = lightColorScheme(
    primary = SakuraPrimaryLight,
    onPrimary = OnSakuraLight,
    primaryContainer = SakuraContainerLight,
    onPrimaryContainer = OnSakuraContainerLight,
    secondary = LilacSecondaryLight,
    onSecondary = OnLilacLight,
    secondaryContainer = LilacContainerLight,
    onSecondaryContainer = OnLilacContainerLight,
    tertiary = PeachTertiaryLight,
    onTertiary = OnPeachLight,
    tertiaryContainer = PeachContainerLight,
    onTertiaryContainer = OnPeachContainerLight,
    error = ErrorLight,
    onError = OnErrorLight,
    errorContainer = ErrorContainerLight,
    onErrorContainer = OnErrorContainerLight,
    background = BackgroundLight,
    onBackground = OnSurfaceLight,
    surface = SurfaceLight,
    onSurface = OnSurfaceLight,
    surfaceVariant = SurfaceVariantLight,
    onSurfaceVariant = OnSurfaceVariantLight,
    outline = OutlineLight
)

private val SoftPastelShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

@Composable
fun MyApplicationTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = SoftPastelShapes,
        content = content
    )
}
