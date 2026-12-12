package cn.openscope.meter.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.openscope.meter.AppViewModel
import cn.openscope.meter.core.GenShape
import cn.openscope.meter.core.Units

@Composable
fun GeneratorScreen(vm: AppViewModel) {
    val gen = vm.generator ?: run {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("请先连接仪表并切换到信号源模式。", color = Palette.textDim)
        }
        return
    }
    val state by gen.state.collectAsState()
    val pinMode by gen.pinMode.collectAsState()
    val message by gen.message.collectAsState()
    var freqText by remember { mutableStateOf("") }
    var lowText by remember { mutableStateOf("") }
    var highText by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize().background(Palette.background).verticalScroll(rememberScrollState())
        .padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("信号发生器", fontSize = 16.sp, color = Palette.text, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Tag(if (pinMode) "逻辑电平输出" else "DAC 输出")
            Spacer(Modifier.width(6.dp))
            ActionButton("刷新", { gen.refresh() })
        }

        Spacer(Modifier.height(12.dp))
        SectionTitle("波形")
        GenShape.entries.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { shape ->
                    ActionButton(shape.label, { gen.setShape(shape) }, Modifier.weight(1f),
                        active = state.shape == shape)
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        SectionTitle("频率")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f).background(Palette.surface2, RoundedCornerShape(8.dp))
                .border(1.dp, Palette.border, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 8.dp)) {
                BasicTextField(value = freqText.ifEmpty { Units.format(state.frequency, "Hz") },
                    onValueChange = { freqText = it }, singleLine = true,
                    textStyle = TextStyle(fontSize = 13.sp, color = Palette.text, fontFamily = FontFamily.Monospace))
            }
            ActionButton("设置", { Units.parse(freqText)?.let { gen.setFrequency(it) }; freqText = "" })
        }
        Text("支持 1k / 10k / 2u5 等写法", fontSize = 10.sp, color = Palette.textDim)

        if (!pinMode && state.shape == GenShape.PULSE) {
            Spacer(Modifier.height(8.dp))
            Stepper("占空比", Units.format(state.duty, "%"),
                { gen.setDuty((state.duty ?: 50.0) - 5) },
                { gen.setDuty((state.duty ?: 50.0) + 5) }, color = Palette.ch2)
        }

        if (!pinMode) {
            Spacer(Modifier.height(10.dp))
            SectionTitle("电平预设 SOUR:LEV:PROF")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("DED" to "默认", "LOW" to "低", "HIGH" to "高", "CUST" to "自定义").forEach { (code, label) ->
                    ActionButton(label, { gen.setLevel(code) }, Modifier.weight(1f),
                        active = state.level == code)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f).background(Palette.surface2, RoundedCornerShape(8.dp))
                    .border(1.dp, Palette.border, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 8.dp)) {
                    BasicTextField(value = lowText.ifEmpty { (state.lowCode ?: 0).toString() },
                        onValueChange = { lowText = it }, singleLine = true,
                        textStyle = TextStyle(fontSize = 13.sp, color = Palette.text, fontFamily = FontFamily.Monospace))
                }
                ActionButton("低电平码", {
                    lowText.toIntOrNull()?.coerceIn(0, 4095)?.let { gen.setLowCode(it) }
                    lowText = ""
                })
                Box(Modifier.weight(1f).background(Palette.surface2, RoundedCornerShape(8.dp))
                    .border(1.dp, Palette.border, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 8.dp)) {
                    BasicTextField(value = highText.ifEmpty { (state.highCode ?: 4095).toString() },
                        onValueChange = { highText = it }, singleLine = true,
                        textStyle = TextStyle(fontSize = 13.sp, color = Palette.text, fontFamily = FontFamily.Monospace))
                }
                ActionButton("高电平码", {
                    highText.toIntOrNull()?.coerceIn(0, 4095)?.let { gen.setHighCode(it) }
                    highText = ""
                })
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ActionButton("方波驱动 FACT", { gen.setSquareDrive(false) },
                    Modifier.weight(1f), active = state.squareDrive == "FACT")
                ActionButton("方波驱动 PWM", { gen.setSquareDrive(true) },
                    Modifier.weight(1f), active = state.squareDrive == "PWM")
                ActionButton("开机 ${if (state.startup == "REST") "恢复" else "关闭"}",
                    { gen.setStartup(state.startup != "REST") }, Modifier.weight(1f))
            }
            Text("当前输出路径：${state.path.ifEmpty { "--" }}", fontSize = 11.sp, color = Palette.textDim)
        } else {
            Text("ZT702S 的信号源为逻辑引脚方波：只能设置频率与占空比，电平固定约 3 V。",
                fontSize = 11.sp, color = Palette.textDim)
        }

        Spacer(Modifier.height(14.dp))
        Box(Modifier.fillMaxWidth().background(
            if (state.output) Palette.accent.copy(alpha = 0.14f) else Palette.surface,
            RoundedCornerShape(10.dp)).border(1.dp, if (state.output) Palette.accent else Palette.border,
            RoundedCornerShape(10.dp))) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("输出", fontSize = 13.sp, color = Palette.text, fontWeight = FontWeight.Bold)
                    Text(if (state.output) "已开启" else "已关闭", fontSize = 11.sp,
                        color = if (state.output) Palette.accent else Palette.textDim)
                }
                ActionButton(if (state.output) "关闭输出" else "开启输出", { gen.setOutput(!state.output) },
                    active = !state.output, color = if (state.output) Palette.error else Palette.accent)
            }
        }

        message?.let {
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().background(Palette.warn.copy(alpha = 0.1f), RoundedCornerShape(8.dp))
                .padding(10.dp)) { Text("提示：$it", color = Palette.warn, fontSize = 12.sp) }
        }
        Spacer(Modifier.height(20.dp))
    }
}
