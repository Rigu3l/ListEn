package com.killywilly.listen.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val DarkScheme = darkColorScheme(
    primary = WireAmber,
    onPrimary = Color(0xFF241600),
    primaryContainer = WireAmberDeep,
    onPrimaryContainer = WireAmberSoft,
    secondary = WireAmberSoft,
    onSecondary = Color(0xFF241600),
    background = Housing,
    onBackground = TapeCream,
    surface = HousingRaised,
    onSurface = TapeCream,
    surfaceVariant = HousingHigh,
    onSurfaceVariant = TapeDim,
    surfaceContainer = HousingHigh,
    surfaceContainerHigh = HousingHighest,
    outline = TapeFaint,
    outlineVariant = HousingHighest,
    error = SignalRed,
    onError = Color(0xFF2A0A08)
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF8A5300),
    onPrimary = Color.White,
    primaryContainer = WireAmberSoft,
    onPrimaryContainer = Color(0xFF2B1800),
    secondary = Color(0xFF6B4400),
    onSecondary = Color.White,
    background = Color(0xFFFBF7F1),
    onBackground = Color(0xFF1A1B1E),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1A1B1E),
    surfaceVariant = Color(0xFFEDE6DB),
    onSurfaceVariant = Color(0xFF4A4E56),
    surfaceContainer = Color(0xFFF4EEE5),
    surfaceContainerHigh = Color(0xFFECE5DA),
    outline = Color(0xFF8A8F99),
    outlineVariant = Color(0xFFD8D2C8),
    error = Color(0xFFB3261E)
)

@Composable
fun ListEnTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val scheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        darkTheme -> DarkScheme
        else -> LightScheme
    }

    MaterialTheme(
        colorScheme = scheme,
        typography = ListEnTypography,
        content = content
    )
}
