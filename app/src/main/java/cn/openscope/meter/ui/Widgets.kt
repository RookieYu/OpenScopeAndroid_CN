package cn.openscope.meter.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 小标签 */
@Composable
fun Tag(label: String, color: Color = Palette.accent) {
    Text(label, fontSize = 10.sp, color = color, fontWeight = FontWeight.Bold,
        modifier = Modifier.background(color.copy(alpha = 0.14f), RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp))
}

/** 分区标题 */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, fontSize = 12.sp, color = Palette.textDim, fontWeight = FontWeight.Bold,
        letterSpacing = 1.sp, modifier = modifier.padding(vertical = 6.dp))
}

/** 数据行：左侧名称，右侧值 */
@Composable
fun DataRow(name: String, value: String, valueColor: Color = Palette.text) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        Text(name, fontSize = 12.sp, color = Palette.textDim)
        Text(value, fontSize = 13.sp, color = valueColor, fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium)
    }
}

/** 按钮 */
@Composable
fun ActionButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
                 active: Boolean = false, color: Color = Palette.accent, enabled: Boolean = true) {
    val bg = if (active) color else Palette.surface2
    val fg = if (active) Palette.background else (if (enabled) Palette.text else Palette.textDim)
    Box(
        modifier.clip(RoundedCornerShape(8.dp))
            .background(if (enabled) bg else Palette.surface)
            .border(BorderStroke(1.dp, if (active) color else Palette.border), RoundedCornerShape(8.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 12.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 12.sp, color = fg, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    }
}

/** 一行等宽按钮 */
@Composable
fun ButtonRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = content)
}

/** 微调按钮：− / 标签 / + */
@Composable
fun Stepper(label: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit,
            modifier: Modifier = Modifier, color: Color = Palette.text) {
    Row(modifier.fillMaxWidth().background(Palette.surface2, RoundedCornerShape(8.dp))
        .border(1.dp, Palette.border, RoundedCornerShape(8.dp)).padding(4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(40.dp).height(36.dp).clip(RoundedCornerShape(6.dp)).background(Palette.surface)
            .clickable { onMinus() }, contentAlignment = Alignment.Center) {
            Text("−", fontSize = 20.sp, color = Palette.textDim)
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, fontSize = 10.sp, color = Palette.textDim)
            Text(value, fontSize = 13.sp, color = color, fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold)
        }
        Box(Modifier.width(40.dp).height(36.dp).clip(RoundedCornerShape(6.dp)).background(Palette.surface)
            .clickable { onPlus() }, contentAlignment = Alignment.Center) {
            Text("+", fontSize = 18.sp, color = Palette.textDim)
        }
    }
}
