package cn.openscope.meter.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.openscope.meter.AppViewModel
import cn.openscope.meter.core.GenShape
import cn.openscope.meter.core.Ladders
import cn.openscope.meter.core.Units

@Composable
fun ScopeScreen(vm: AppViewModel) {
    val eng = vm.scopeEngine ?: return
    val settings by eng.settings.collectAsState()
    val status by eng.status.collectAsState()
    val frame by eng.frame.collectAsState()
    val meas by eng.measurements.collectAsState()
    val info by eng.info.collectAsState()
    val fps by eng.fps.collectAsState()
    val running by eng.running.collectAsState()

    var showCh1 by remember { mutableStateOf(true) }
    var showCh2 by remember { mutableStateOf(true) }
    var persistence by remember { mutableStateOf(false) }
    var showMeas by remember { mutableStateOf(true) }
    var showControls by remember { mutableStateOf(true) }
    var trigExpanded by remember { mutableStateOf(false) }
    var ch1Expanded by remember { mutableStateOf(false) }
    var ch2Expanded by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().background(Palette.background)) {
        // 顶栏
        Row(Modifier.fillMaxWidth().background(Palette.surface).padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("示波器", fontSize = 15.sp, color = Palette.text, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(8.dp))
            info?.let { Tag("${it.model} · ${it.firmware}") }
            Spacer(Modifier.weight(1f))
            status?.let { st ->
                Tag(if (st.stopped) "已停止" else "运行中", if (st.stopped) Palette.warn else Palette.accent)
            }
            Spacer(Modifier.width(6.dp))
            Text("${fps.toInt()} fps", fontSize = 10.sp, color = Palette.textDim, fontFamily = FontFamily.Monospace)
        }

        // 波形区
        Box(Modifier.fillMaxWidth().weight(1f).background(Palette.background)) {
            WaveformView(frame, settings, Modifier.fillMaxSize(), showCh1, showCh2, persistence,
                onTriggerDrag = { eng.setTriggerPosition(it * 100.0) },
                onDoubleTap = { eng.autoSetup() })
            // 角标：时基 / 触发电平
            Row(Modifier.align(Alignment.TopStart).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                settings?.let {
                    Tag("时基 ${Units.format(it.timeScale, "s/div")}", Palette.textDim)
                    Tag("触发 ${it.triggerSource} · ${if (it.triggerRising) "上升沿" else "下降沿"}", Palette.trigger)
                }
            }
            // 通道标识
            Column(Modifier.align(Alignment.TopEnd).padding(8.dp), horizontalAlignment = Alignment.End) {
                if (showCh1) settings?.channel(1)?.let {
                    Tag("CH1 ${Units.format(it.scale, "V/div")}", Palette.ch1)
                }
                Spacer(Modifier.height(4.dp))
                if (showCh2) settings?.channel(2)?.let {
                    Tag("CH2 ${Units.format(it.scale, "V/div")}", Palette.ch2)
                }
            }
        }

        // 测量条
        if (showMeas) {
            Row(Modifier.fillMaxWidth().background(Palette.surface2).padding(horizontal = 10.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.SpaceEvenly) {
                MeasCell("频率", meas?.frequency?.let { Units.format(it, "Hz") } ?: "--", Palette.ch1)
                MeasCell("峰峰值", meas?.vpp?.let { Units.format(it, "V") } ?: "--", Palette.ch1)
                MeasCell("有效值", meas?.rms?.let { Units.format(it, "V") } ?: "--", Palette.ch1)
                MeasCell("周期", meas?.period?.let { Units.format(it, "s") } ?: "--", Palette.text)
                MeasCell("占空比", meas?.duty?.let { "%.1f %%".format(it) } ?: "--", Palette.text)
            }
        }

        // 控制区
        Column(Modifier.fillMaxWidth().height(if (showControls) 300.dp else 44.dp)
            .background(Palette.surface).verticalScroll(rememberScrollState()).padding(10.dp)) {
            // 运行控制行
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                ActionButton(if (status?.stopped == true) "运行" else "停止",
                    { if (status?.stopped == true) eng.run() else eng.stopAcq() },
                    Modifier.weight(1f), active = status?.stopped == true)
                ActionButton("单次", { eng.single() }, Modifier.weight(0.8f))
                ActionButton("强制", { eng.force() }, Modifier.weight(0.8f))
                ActionButton("自动", { eng.autoSetup() }, Modifier.weight(0.8f))
                ActionButton("≡", { showControls = !showControls }, Modifier.weight(0.5f))
            }
            if (showControls) {
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionButton("测量 ${if (showMeas) "开" else "关"}", { showMeas = !showMeas },
                        Modifier.weight(1f), active = showMeas)
                    ActionButton("余辉", { persistence = !persistence }, Modifier.weight(1f), active = persistence)
                    ActionButton("CH1", { showCh1 = !showCh1 }, Modifier.weight(1f), active = showCh1, color = Palette.ch1)
                    ActionButton("CH2", { showCh2 = !showCh2 }, Modifier.weight(1f), active = showCh2, color = Palette.ch2)
                }
                Spacer(Modifier.height(10.dp))

                settings?.let { s ->
                    // 时基
                    SectionTitle("水平 · 时基")
                    Stepper("秒 / 格", Units.format(s.timeScale, "s"),
                        { eng.stepTimeScale(-1) }, { eng.stepTimeScale(1) }, color = Palette.accent)
                    Spacer(Modifier.height(6.dp))
                    Stepper("触发位置", "%.0f %%".format(s.triggerPosition),
                        { eng.setTriggerPosition(s.triggerPosition - 5) },
                        { eng.setTriggerPosition(s.triggerPosition + 5) }, color = Palette.trigger)

                    // 触发
                    SectionTitle("触发")
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ActionButton("CH1", { eng.setTriggerSource(1) }, Modifier.weight(1f),
                            active = s.triggerSource == 1, color = Palette.ch1)
                        ActionButton("CH2", { eng.setTriggerSource(2) }, Modifier.weight(1f),
                            active = s.triggerSource == 2, color = Palette.ch2)
                        ActionButton(if (s.triggerRising) "↑ 上升沿" else "↓ 下降沿",
                            { eng.setTriggerSlope(!s.triggerRising) }, Modifier.weight(1.4f))
                        ActionButton(if (s.triggerMode == "EDGE") "边沿触发" else s.triggerMode,
                            { trigExpanded = !trigExpanded }, Modifier.weight(1.4f))
                    }
                    if (trigExpanded) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("EDGE" to "边沿", "PULS" to "脉宽", "RUNT" to "毛刺", "SLOP" to "上升/下降时间").forEach { (code, label) ->
                                ActionButton(label, { eng.setTriggerMode(code) }, Modifier.weight(1f),
                                    active = s.triggerMode == code)
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Stepper("触发电平", Units.format(s.triggerLevel ?: 0.0, "V"),
                        { eng.setTriggerLevel((s.triggerLevel ?: 0.0) - s.channel(s.triggerSource).scale / 2) },
                        { eng.setTriggerLevel((s.triggerLevel ?: 0.0) + s.channel(s.triggerSource).scale / 2) },
                        color = Palette.trigger)

                    // 通道
                    SectionTitle("垂直 · 通道")
                    ChannelControls(1, s.channel(1), eng, ch1Expanded) { ch1Expanded = it }
                    Spacer(Modifier.height(6.dp))
                    ChannelControls(2, s.channel(2), eng, ch2Expanded) { ch2Expanded = it }
                }
            }
        }
    }
}

@Composable
private fun MeasCell(name: String, value: String, color: androidx.compose.ui.graphics.Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(name, fontSize = 10.sp, color = Palette.textDim)
        Text(value, fontSize = 12.sp, color = color, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun ChannelControls(
    ch: Int, c: cn.openscope.meter.core.ChannelSettings,
    eng: cn.openscope.meter.core.ScopeEngine,
    expanded: Boolean, onExpand: (Boolean) -> Unit
) {
    val color = if (ch == 1) Palette.ch1 else Palette.ch2
    Row(Modifier.fillMaxWidth().background(Palette.surface2, RoundedCornerShape(8.dp))
        .border(1.dp, Palette.border, RoundedCornerShape(8.dp)).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        ActionButton("CH$ch ${if (c.enabled) "开" else "关"}", { eng.setChannelEnabled(ch, !c.enabled) },
            Modifier.weight(1f), active = c.enabled, color = color)
        Spacer(Modifier.width(8.dp))
        ActionButton(if (c.acCoupled) "交流" else "直流", { eng.setCoupling(ch, !c.acCoupled) },
            Modifier.weight(0.8f))
        Spacer(Modifier.width(8.dp))
        ActionButton("探头上", { onExpand(!expanded) }, Modifier.weight(0.8f), active = expanded)
    }
    if (expanded) {
        Spacer(Modifier.height(6.dp))
        Stepper("伏 / 格", Units.format(c.scale, "V"),
            { eng.stepChannelScale(ch, -1) }, { eng.stepChannelScale(ch, 1) }, color = color)
        Spacer(Modifier.height(6.dp))
        Stepper("垂直偏移", Units.format(c.offset, "V"),
            { eng.setChannelOffset(ch, c.offset - c.scale / 2) },
            { eng.setChannelOffset(ch, c.offset + c.scale / 2) }, color = color)
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(1.0, 10.0, 100.0).forEach { f ->
                ActionButton("${f.toInt()}×", { eng.setProbe(ch, f) }, Modifier.weight(1f),
                    active = c.probe == f)
            }
        }
    }
}
