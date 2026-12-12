package cn.openscope.meter.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** 仪器风格配色（深色背景 + 高对比波形色）。 */
object Palette {
    val background = Color(0xFF0B0E11)
    val surface = Color(0xFF141A20)
    val surface2 = Color(0xFF1C242C)
    val border = Color(0xFF2C3844)
    val text = Color(0xFFE6EDF3)
    val textDim = Color(0xFF8B98A5)
    val accent = Color(0xFF3DDC84)      // 主色（绿）
    val ch1 = Color(0xFFFFD54F)         // CH1 黄
    val ch2 = Color(0xFF4FC3F7)         // CH2 青蓝
    val trigger = Color(0xFFFF7043)     // 触发 橙
    val warn = Color(0xFFFFA726)
    val error = Color(0xFFFF5252)
    val grid = Color(0xFF26313C)
    val gridMinor = Color(0xFF1A222B)
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val scheme = darkColorScheme(
        primary = Palette.accent,
        onPrimary = Palette.background,
        secondary = Palette.ch2,
        background = Palette.background,
        onBackground = Palette.text,
        surface = Palette.surface,
        onSurface = Palette.text,
        surfaceVariant = Palette.surface2,
        onSurfaceVariant = Palette.textDim,
        error = Palette.error,
        outline = Palette.border,
    )
    MaterialTheme(colorScheme = scheme, content = content)
}
