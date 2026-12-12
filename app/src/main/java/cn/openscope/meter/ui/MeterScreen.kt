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

@Composable
fun MeterScreen(vm: AppViewModel) {
    val meter = vm.meter ?: run {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("请先连接仪表并切换到万用表模式。", color = Palette.textDim)
        }
        return
    }
    val reading by meter.reading.collectAsState()
    val stats by meter.stats.collectAsState()
    val ranges by meter.ranges.collectAsState()
    val history by meter.history.collectAsState()
    val error by meter.error.collectAsState()
    val rel by meter.rel.collectAsState()
    val hold by meter.hold.collectAsState()

    Column(Modifier.fillMaxSize().background(Palette.background).verticalScroll(rememberScrollState())
        .padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("万用表", fontSize = 16.sp, color = Palette.text, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Tag(if (reading?.autoRange != false) "自动量程" else "手动量程",
                if (reading?.autoRange != false) Palette.accent else Palette.warn)
            Spacer(Modifier.width(6.dp))
            Tag(if (hold) "保持" else "实时", if (hold) Palette.warn else Palette.textDim)
        }

        // 大读数：工程前缀与单位按 SYST:DMM:RES? 的功能索引决定
        Box(Modifier.fillMaxWidth().height(156.dp).background(Palette.surface, RoundedCornerShape(14.dp))
            .border(1.dp, Palette.border, RoundedCornerShape(14.dp)).padding(16.dp)) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Tag(reading?.function?.label ?: "未知功能", Palette.accent)
                    Spacer(Modifier.width(8.dp))
                    if (reading?.overload == true) Tag("超量程 OL", Palette.error)
                    reading?.healthText?.let { Tag(it, Palette.textDim) }
                    if (reading?.relative == true) Tag("REL", Palette.ch2)
                }
                Spacer(Modifier.height(6.dp))
                val displayValue = reading?.value?.let { v -> if (rel != null) v - rel!! else v }
                val shown = if (reading?.overload == true) "OL"
                    else if (displayValue == null) "----"
                    else Units.siText(displayValue).let { "${it.first} ${it.second}" }
                Text(shown.trim(), fontSize = 46.sp, color = if (reading?.overload == true) Palette.error else Palette.text,
                    fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Light, maxLines = 1)
                val unit = reading?.function?.unit ?: ""
                Text(unit, fontSize = 19.sp, color = Palette.textDim, fontFamily = FontFamily.Monospace)
                reading?.secondary?.let { v ->
                    Text("副读数 ${Units.format(v, "Hz")}", fontSize = 12.sp, color = Palette.ch2)
                }
            }
        }

        error?.let {
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().background(Palette.error.copy(alpha = 0.1f), RoundedCornerShape(8.dp))
                .padding(10.dp)) { Text("提示：$it", color = Palette.warn, fontSize = 12.sp) }
        }

        Spacer(Modifier.height(10.dp))
        SectionTitle("测量功能（与仪表档位旋钮一致）")
        MeterFunction.entries.chunked(4).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { fn ->
                    ActionButton(fn.label, { meter.select(fn) }, Modifier.weight(1f),
                        active = reading?.function == fn)
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        SectionTitle("量程")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ActionButton("AUTO", { meter.autoRange() }, Modifier.weight(1f),
                active = reading?.autoRange != false)
            ranges.labels.take(7).forEachIndexed { i, label ->
                ActionButton(label, { meter.manualRange(i + 1) }, Modifier.weight(1f),
                    active = reading?.rangeIndex == i + 1 && reading?.autoRange == false)
            }
        }

        Spacer(Modifier.height(10.dp))
        SectionTitle("附加功能")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ActionButton("HOLD ${if (hold) "开" else "关"}", { meter.toggleHold() }, Modifier.weight(1f),
                active = hold)
            ActionButton("REL ${if (rel == null) "设" else "清"}",
                { if (rel == null) meter.setRelative() else meter.clearRelative() },
                Modifier.weight(1f), active = rel != null)
            ActionButton("副读数 Hz", { reading?.secondaryQuantity?.let { meter.setSecondaryFrequency(it != 5) } },
                Modifier.weight(1f), active = reading?.secondaryQuantity == 5)
            ActionButton("°C/°F", { meter.setTemperatureUnit(reading?.function == MeterFunction.TEMP) },
                Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ActionButton("重置统计", { meter.resetStatistics() }, Modifier.weight(1f))
        }
        stats?.let { s ->
            Spacer(Modifier.height(6.dp))
            Text("统计  n=${s.count}  min=${s.min ?: "--"}  max=${s.max ?: "--"}  avg=${s.avg ?: "--"}",
                fontSize = 11.sp, color = Palette.textDim, fontFamily = FontFamily.Monospace)
        }

        Spacer(Modifier.height(12.dp))
        SectionTitle("趋势图（最近 ${history.size} 点）")
        Box(Modifier.fillMaxWidth().height(110.dp).background(Palette.surface, RoundedCornerShape(10.dp))
            .border(1.dp, Palette.border, RoundedCornerShape(10.dp))) { TrendChart(history) }
        Spacer(Modifier.height(16.dp))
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
