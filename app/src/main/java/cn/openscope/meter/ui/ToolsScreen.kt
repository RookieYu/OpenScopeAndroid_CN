package cn.openscope.meter.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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

@Composable
fun ToolsScreen(vm: AppViewModel) {
    val eng = vm.scopeEngine ?: return
    val log by vm.log.collectAsState()
    val result by vm.scpiResult.collectAsState()
    val info by eng.info.collectAsState()
    val parallel by vm.parallel.collectAsState()
    val mode by vm.mode.collectAsState()
    val screen = vm.screen
    val blanked by (screen?.blanked ?: kotlinx.coroutines.flow.flowOf(false)).collectAsState(false)
    val autoBlank by (screen?.autoBlank ?: kotlinx.coroutines.flow.flowOf(true)).collectAsState(true)
    val originalBrightness by (screen?.original ?: kotlinx.coroutines.flow.flowOf<Int?>(null)).collectAsState(null)
    val screenSupported by (screen?.supported ?: kotlinx.coroutines.flow.flowOf(true)).collectAsState(true)
    val screenMsg by (screen?.message ?: kotlinx.coroutines.flow.flowOf<String?>(null)).collectAsState(null)
    var command by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize().background(Palette.background).verticalScroll(rememberScrollState())
        .padding(14.dp)) {
        Text("工具与诊断", fontSize = 16.sp, color = Palette.text, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))

        SectionTitle("仪表信息")
        Box(Modifier.fillMaxWidth().background(Palette.surface, RoundedCornerShape(10.dp))
            .border(1.dp, Palette.border, RoundedCornerShape(10.dp)).padding(12.dp)) {
            Column {
                DataRow("型号", info?.model?.ifEmpty { "未知" } ?: "未读取")
                DataRow("固件", info?.firmware?.ifEmpty { "未知" } ?: "未读取")
                DataRow("通道数", info?.channels?.toString() ?: "--")
                DataRow("最大存储深度", info?.maxRecord?.let { "$it 点" } ?: "--")
                DataRow("标识", info?.idn?.ifEmpty { "--" } ?: "--")
            }
        }

        Spacer(Modifier.height(12.dp))
        SectionTitle("仪表屏幕（连接后自动熄灭）")
        Box(Modifier.fillMaxWidth().background(Palette.surface, RoundedCornerShape(10.dp))
            .border(1.dp, Palette.border, RoundedCornerShape(10.dp)).padding(12.dp)) {
            Column {
                Text("当前状态：${if (blanked) "已熄灭" else "点亮"}　原始亮度：${originalBrightness?.let { "$it%" } ?: "--"}",
                    fontSize = 12.sp, color = if (blanked) Palette.warn else Palette.text)
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth()) {
                    ActionButton(if (blanked) "点亮屏幕" else "熄灭屏幕",
                        { vm.setScreenBlank(!blanked) }, Modifier.weight(1f), active = blanked)
                    Spacer(Modifier.width(8.dp))
                    ActionButton("自动熄屏 ${if (autoBlank) "开" else "关"}",
                        { vm.setAutoBlank(!autoBlank) }, Modifier.weight(1f), active = autoBlank)
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth()) {
                    ActionButton("断开连接并恢复亮度", { vm.disconnectWithRestore() }, Modifier.weight(1f))
                }
                if (!screenSupported) {
                    Spacer(Modifier.height(6.dp))
                    Text("仪表不支持背光设置，此功能不可用。", fontSize = 10.sp, color = Palette.error)
                }
                screenMsg?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, fontSize = 10.sp, color = Palette.textDim)
                }
                Spacer(Modifier.height(6.dp))
                Text("说明：连接后通过固件原生命令熄灭仪表屏幕；点“点亮屏幕”可手动恢复。物理拔线时链路已断，固件不会自动恢复亮度，请重新连接后再点“点亮屏幕”。",
                    fontSize = 10.sp, color = Palette.textDim)
            }
        }

        Spacer(Modifier.height(12.dp))
        SectionTitle("会话模式（zoyi_gui）")
        Text("当前仪表模式：${mode.label}。切换页面会发送 SYST:MODE；USB 下会等待仪表重新枚举。",
            fontSize = 11.sp, color = Palette.textDim)
        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            ActionButton("并行会话 ${if (parallel) "开" else "关"}",
                { vm.setParallel(!parallel) }, Modifier.weight(1f), active = parallel)
        }
        Text("并行会话相当于 zoyi_gui 的“切换模式时保持链路”（SYST:PAR ON），仅新版固件支持；关闭后需重新连接。",
            fontSize = 10.sp, color = Palette.textDim)

        Spacer(Modifier.height(12.dp))
        SectionTitle("SCPI 控制台")
        Box(Modifier.fillMaxWidth().background(Palette.surface2, RoundedCornerShape(8.dp))
            .border(1.dp, Palette.border, RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicTextField(value = command, onValueChange = { command = it }, singleLine = true,
                    textStyle = TextStyle(fontSize = 13.sp, color = Palette.text, fontFamily = FontFamily.Monospace),
                    modifier = Modifier.weight(1f))
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth()) {
            ActionButton("查询 (?)", { vm.scpiQuery(command) }, Modifier.weight(1f), active = true)
            Spacer(Modifier.width(8.dp))
            ActionButton("发送", { vm.scpiCommand(command) }, Modifier.weight(1f))
        }
        if (result.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().background(Palette.surface, RoundedCornerShape(8.dp)).padding(10.dp)) {
                Text(result, color = Palette.accent, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            }
        }

        Spacer(Modifier.height(12.dp))
        SectionTitle("通信日志（最新在上）")
        Box(Modifier.fillMaxWidth().background(Palette.surface, RoundedCornerShape(8.dp))
            .border(1.dp, Palette.border, RoundedCornerShape(8.dp)).padding(10.dp)
            .height(220.dp)) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (log.isEmpty()) Text("（暂无日志）", color = Palette.textDim, fontSize = 11.sp)
                log.asReversed().forEach { line ->
                    val color = when {
                        line.startsWith("!") -> Palette.error
                        line.startsWith(".") -> Palette.accent
                        line.startsWith("->") -> Palette.ch2
                        else -> Palette.textDim
                    }
                    Text(line, color = color, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
