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
            Text("请先连接仪表。", color = Palette.textDim)
        }
        return
    }
    val state by gen.state.collectAsState()
    val voltsMode by gen.voltsMode.collectAsState()
    val message by gen.message.collectAsState()
    var freqText by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize().background(Palette.background).verticalScroll(rememberScrollState())
        .padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("信号发生器", fontSize = 16.sp, color = Palette.text, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            ActionButton("刷新", { gen.refresh() })
        }

        Spacer(Modifier.height(12.dp))
        SectionTitle("波形")
        val shapes = GenShape.entries.filter { it != GenShape.ARB }
        shapes.chunked(4).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { shape ->
                    ActionButton(shape.label, { gen.setShape(shape) }, Modifier.weight(1f),
                        active = state.shape == shape)
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        SectionTitle("频率")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f).background(Palette.surface2, RoundedCornerShape(8.dp))
                .border(1.dp, Palette.border, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 8.dp)) {
                BasicTextField(value = freqText.ifEmpty { Units.format(state.frequency, "Hz") },
                    onValueChange = { freqText = it }, singleLine = true,
                    textStyle = TextStyle(fontSize = 13.sp, color = Palette.text, fontFamily = FontFamily.Monospace))
            }
            ActionButton("设置", {
                Units.parse(freqText)?.let { gen.setFrequency(it) }
                freqText = ""
            })
        }
        Text("支持 1k / 10k / 2u5 等写法", fontSize = 10.sp, color = Palette.textDim)

        Spacer(Modifier.height(12.dp))
        SectionTitle("幅度 / 电平")
        if (voltsMode == true) {
            Stepper("峰峰值", Units.format(state.amplitude, "V"),
                { gen.setAmplitude((state.amplitude ?: 1.0) * 0.9) },
                { gen.setAmplitude((state.amplitude ?: 1.0) * 1.1) }, color = Palette.ch2)
        } else {
            Text("本机为电平预设模式（DED/LOW/HIGH/CUST）", fontSize = 11.sp, color = Palette.textDim)
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("DED" to "默认", "LOW" to "低", "HIGH" to "高", "CUST" to "自定义").forEach { (code, label) ->
                    ActionButton(label, { gen.setLevel(code) }, Modifier.weight(1f),
                        active = state.level == code)
                }
            }
        }
        if (state.shape == GenShape.PULSE) {
            Spacer(Modifier.height(8.dp))
            Stepper("占空比", Units.format(state.duty, "%"),
                { gen.setDuty((state.duty ?: 50.0) - 5) },
                { gen.setDuty((state.duty ?: 50.0) + 5) }, color = Palette.ch2)
        }

        Spacer(Modifier.height(16.dp))
        Box(Modifier.fillMaxWidth().background(if (state.output) Palette.accent.copy(alpha = 0.14f) else Palette.surface,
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
                .padding(10.dp)) {
                Text("提示：$it", color = Palette.warn, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(20.dp))
    }
}
