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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.openscope.meter.AppViewModel
import cn.openscope.meter.core.MeterFunction
import cn.openscope.meter.core.Units
import kotlin.math.abs

@Composable
fun MeterScreen(vm: AppViewModel) {
    val meter = vm.meter ?: run {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("请先连接仪表，并在连接页启动万用表。", color = Palette.textDim)
        }
        return
    }
    val reading by meter.reading.collectAsState()
    val history by meter.history.collectAsState()
    val error by meter.error.collectAsState()
    val rel by meter.rel.collectAsState()
    val hold by meter.hold.collectAsState()

    Column(Modifier.fillMaxSize().background(Palette.background).verticalScroll(rememberScrollState())
        .padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("万用表", fontSize = 16.sp, color = Palette.text, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Tag(if (hold) "保持" else "实时", if (hold) Palette.warn else Palette.accent)
        }

        // 大读数
        Box(Modifier.fillMaxWidth().height(160.dp).background(Palette.surface, RoundedCornerShape(14.dp))
            .border(1.dp, Palette.border, RoundedCornerShape(14.dp)).padding(16.dp)) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    reading?.function?.let { Tag(it.label, Palette.accent) }
                        ?: reading?.rawFunction?.let { Tag(it, Palette.textDim) }
                    Spacer(Modifier.width(8.dp))
                    if (reading?.overload == true) Tag("超量程", Palette.error)
                    if (rel != null) Tag("相对值", Palette.ch2)
                }
                Spacer(Modifier.height(8.dp))
                val displayValue = reading?.value?.let { v -> if (rel != null) v - rel!! else v }
                val text = when {
                    reading?.overload == true -> "OL"
                    displayValue == null -> "----"
                    else -> formatReading(displayValue, reading?.function)
                }
                Text(text, fontSize = 48.sp, color = if (reading?.overload == true) Palette.error else Palette.text,
                    fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Light,
                    maxLines = 1)
                Text(reading?.function?.unit ?: "", fontSize = 20.sp, color = Palette.textDim,
                    fontFamily = FontFamily.Monospace)
            }
        }

        error?.let {
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().background(Palette.error.copy(alpha = 0.1f), RoundedCornerShape(8.dp))
                .padding(10.dp)) {
                Text("提示：$it", color = Palette.warn, fontSize = 12.sp)
            }
        }

        Spacer(Modifier.height(12.dp))
        SectionTitle("测量功能")
        val functions = listOf(
            MeterFunction.VDC, MeterFunction.VAC, MeterFunction.ADC, MeterFunction.AAC,
            MeterFunction.OHM, MeterFunction.CONT, MeterFunction.DIODE, MeterFunction.CAP, MeterFunction.TEMP
        )
        functions.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { fn ->
                    ActionButton(fn.label, { meter.select(fn) }, Modifier.weight(1f),
                        active = reading?.function == fn)
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        SectionTitle("量程与保持")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton("自动量程", { meter.autoRange() }, Modifier.weight(1f))
            ActionButton("REL 清零", { if (rel == null) meter.setRelative() else meter.clearRelative() },
                Modifier.weight(1f), active = rel != null)
            ActionButton("HOLD 保持", { meter.toggleHold() }, Modifier.weight(1f), active = hold)
        }

        Spacer(Modifier.height(12.dp))
        SectionTitle("趋势图（最近 ${history.size} 点）")
        Box(Modifier.fillMaxWidth().height(110.dp).background(Palette.surface, RoundedCornerShape(10.dp))
            .border(1.dp, Palette.border, RoundedCornerShape(10.dp))) {
            TrendChart(history)
        }

        Spacer(Modifier.height(16.dp))
    }
}

private fun formatReading(v: Double, fn: MeterFunction?): String {
    val a = abs(v)
    return when {
        a == 0.0 -> "0"
        a >= 1e6 -> String.format(java.util.Locale.ROOT, "%.3f M", v / 1e6)
        a >= 1e3 -> String.format(java.util.Locale.ROOT, "%.3f k", v / 1e3)
        a >= 1.0 -> String.format(java.util.Locale.ROOT, "%.4f", v)
        a >= 1e-3 -> String.format(java.util.Locale.ROOT, "%.4f m", v * 1e3)
        a >= 1e-6 -> String.format(java.util.Locale.ROOT, "%.3f µ", v * 1e6)
        else -> String.format(java.util.Locale.ROOT, "%.3e", v)
    }
}

@Composable
private fun TrendChart(values: List<Double>) {
    androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        if (values.size < 2) return@Canvas
        val min = values.min()
        val max = values.max()
        val range = (max - min).coerceAtLeast(1e-12)
        val path = androidx.compose.ui.graphics.Path()
        values.forEachIndexed { i, v ->
            val x = i.toFloat() / (values.size - 1) * w
            val y = h - ((v - min) / range).toFloat() * (h - 16f) - 8f
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, Palette.accent, style = androidx.compose.ui.graphics.drawscope.Stroke(2f))
    }
}
