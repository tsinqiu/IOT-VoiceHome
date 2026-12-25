package edu.jnu.voicehome.designsys

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.jnu.voicehome.data.ThemeMode

/**
 * 智语家 VoiceHome 设计系统（借鉴 Nodyssey 轻盈层叠 & 石墨青 #35606E 种子色阶）
 */
object Spacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
}

val ControlShape: Shape = RoundedCornerShape(14.dp)

val VoiceHomeShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Immutable
data class VoiceHomeExtraColors(
    val warningContainer: Color,
    val onWarningContainer: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val success: Color,
    val warning: Color,
    val onWarning: Color,
)

@Immutable
data class VoiceHomeLayers(
    val page: Color,
    val card: Color,
    val divider: Color,
    val cardBorder: Color,
    val chartLight: Color,
    val chartTemp: Color,
)

private val LightExtraColors = VoiceHomeExtraColors(
    warningContainer = Color(0xFFF7E3A6),
    onWarningContainer = Color(0xFF4E3D00),
    successContainer = Color(0xFFBFE9C8),
    onSuccessContainer = Color(0xFF0A2E15),
    success = Color(0xFF1B6B3A),
    warning = Color(0xFF7A5A00),
    onWarning = Color(0xFFFFFFFF),
)

private val DarkExtraColors = VoiceHomeExtraColors(
    warningContainer = Color(0xFF4E4426),
    onWarningContainer = Color(0xFFF7E3A6),
    successContainer = Color(0xFF244A2F),
    onSuccessContainer = Color(0xFFBFE9C8),
    success = Color(0xFF7FD79B),
    warning = Color(0xFFE5C07B),
    onWarning = Color(0xFF3F2E00),
)

private val LightLayers = VoiceHomeLayers(
    page = Color(0xFFEEF3F5),
    card = Color(0xFFFFFFFF),
    divider = Color(0xFFE1E8EC),
    cardBorder = Color(0xFFDDE6EB),
    chartLight = Color(0xFF006576),
    chartTemp = Color(0xFFD97706),
)

private val DarkLayers = VoiceHomeLayers(
    page = Color(0xFF0E1416),
    card = Color(0xFF172024),
    divider = Color(0xFF273338),
    cardBorder = Color(0xFF233036),
    chartLight = Color(0xFF7AD0E3),
    chartTemp = Color(0xFFF5B762),
)

// 石墨青 (#35606E) Material 3 Light Scheme
private val GraphiteTealLightScheme = lightColorScheme(
    primary = Color(0xFF1E5D6D),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFCDE9F2),
    onPrimaryContainer = Color(0xFF052D37),
    secondary = Color(0xFF4B626A),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCFE6EF),
    onSecondaryContainer = Color(0xFF071E26),
    tertiary = Color(0xFF565D7E),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFDDE1FF),
    onTertiaryContainer = Color(0xFF131A37),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFEEF3F5),
    onBackground = Color(0xFF151D20),
    surface = Color(0xFFEEF3F5),
    onSurface = Color(0xFF151D20),
    surfaceVariant = Color(0xFFDCE5E9),
    onSurfaceVariant = Color(0xFF46555B),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF6FAFB),
    surfaceContainer = Color(0xFFEDF3F5),
    surfaceContainerHigh = Color(0xFFE4ECEF),
    surfaceContainerHighest = Color(0xFFDCE5E8),
    outline = Color(0xFF718086),
    outlineVariant = Color(0xFFC6D3D8),
)

// 石墨青 (#35606E) Material 3 Dark Scheme
private val GraphiteTealDarkScheme = darkColorScheme(
    primary = Color(0xFF83CFE2),
    onPrimary = Color(0xFF003642),
    primaryContainer = Color(0xFF164A58),
    onPrimaryContainer = Color(0xFFCDE9F2),
    secondary = Color(0xFFB3CBD4),
    onSecondary = Color(0xFF1E333B),
    secondaryContainer = Color(0xFF344A52),
    onSecondaryContainer = Color(0xFFCFE6EF),
    tertiary = Color(0xFFBEC5EB),
    onTertiary = Color(0xFF282F4D),
    tertiaryContainer = Color(0xFF3E4565),
    onTertiaryContainer = Color(0xFFDDE1FF),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF0E1416),
    onBackground = Color(0xFFE1E9EC),
    surface = Color(0xFF0E1416),
    onSurface = Color(0xFFE1E9EC),
    surfaceVariant = Color(0xFF253237),
    onSurfaceVariant = Color(0xFFA7B7BD),
    surfaceContainerLowest = Color(0xFF0B1012),
    surfaceContainerLow = Color(0xFF141C1F),
    surfaceContainer = Color(0xFF192226),
    surfaceContainerHigh = Color(0xFF212C30),
    surfaceContainerHighest = Color(0xFF2B373C),
    outline = Color(0xFF7B8C93),
    outlineVariant = Color(0xFF334248),
)

private val VoiceHomeTypography = Typography(
    headlineSmall = TextStyle(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal),
    labelLarge = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium),
)

val LocalExtraColors = staticCompositionLocalOf { LightExtraColors }
val LocalLayers = staticCompositionLocalOf { LightLayers }
val LocalIsDarkTheme = staticCompositionLocalOf { false }

@Composable
fun VoiceHomeTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val isDark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val scheme = if (isDark) GraphiteTealDarkScheme else GraphiteTealLightScheme
    val extras = if (isDark) DarkExtraColors else LightExtraColors
    val layers = if (isDark) DarkLayers else LightLayers

    CompositionLocalProvider(
        LocalExtraColors provides extras,
        LocalLayers provides layers,
        LocalIsDarkTheme provides isDark,
    ) {
        MaterialTheme(
            colorScheme = scheme,
            typography = VoiceHomeTypography,
            shapes = VoiceHomeShapes,
            content = content,
        )
    }
}
