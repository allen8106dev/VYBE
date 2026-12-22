package com.allen.vybe.ui.theme

import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val RiffPlumElectric = Color(0xFFD02BFF)
val RiffPlumLavender = Color(0xFFC7A1FF)
private val RiffPlumColors = darkColorScheme(
    primary = RiffPlumElectric,
    onPrimary = Color(0xFF1B0024),
    primaryContainer = Color(0xFF351344),
    onPrimaryContainer = Color(0xFFF0D7FF),
    secondary = RiffPlumLavender,
    onSecondary = Color(0xFF21142E),
    secondaryContainer = Color(0xFF30243E),
    onSecondaryContainer = Color(0xFFE9D7FF),
    tertiary = Color(0xFFE4B9FF),
    background = Color(0xFF0F0622),
    surface = Color(0xFF15101D),
    surfaceVariant = Color(0xFF241B2E),
    onBackground = Color(0xFFF6EFFA),
    onSurface = Color(0xFFF6EFFA),
    onSurfaceVariant = Color(0xFFBDB1C8),
    outline = Color(0xFF5A4C66),
    outlineVariant = Color(0xFF392D44),
    inverseSurface = Color(0xFFECE2F3),
    inverseOnSurface = Color(0xFF2A2230),
    inversePrimary = Color(0xFF7F16A8)
)
@Composable
fun RiffPlumTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = RiffPlumColors, typography = Typography, content = content)
}
