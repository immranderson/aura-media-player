package com.tomdroid.auramediaplayer.playerui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val PlayerColors = darkColorScheme(
    primary = Color(0xFFF5F5F5),
    onPrimary = Color(0xFF141414),
    secondary = Color(0xFFD1D1D1),
    onSecondary = Color(0xFF171717),
    secondaryContainer = Color(0xFF373737),
    onSecondaryContainer = Color(0xFFF5F5F5),
    background = Color(0xFF101010),
    onBackground = Color(0xFFF5F5F5),
    surface = Color(0xFF202020),
    onSurface = Color(0xFFF5F5F5),
    surfaceVariant = Color(0xFF303030),
    onSurfaceVariant = Color(0xFFC7C7C7),
    outline = Color(0xFF969696),
    outlineVariant = Color(0xFF454545),
)

@Composable
fun AuraMediaPlayerTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = PlayerColors, typography = Typography, content = content)
}
