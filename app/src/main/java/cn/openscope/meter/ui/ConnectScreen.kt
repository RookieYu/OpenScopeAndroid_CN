package cn.openscope.meter.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import cn.openscope.meter.ConnectionState

@Composable
fun ConnectScreen(vm: AppViewModel) {
    val state by vm.connection.collectAsState()
    val log by vm.log.collectAsState()
    var host by remember { mutableStateOf("192.168.4.1") }
    var port by remember { mutableStateOf("5025") }

    Column(
        Modifier.fillMaxSize().background(Palette.background).verticalScroll(rememberScrollState())
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(32.dp))
        // 标志
        Box(Modifier.size(72.dp).background(Palette.surface2, RoundedCornerShape(16.dp))
            .border(1.dp, Palette.border, RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center) {
            Text("∿", fontSize = 46.sp, color = Palette.accent, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(12.dp))
        Text("示波万用表", fontSize = 26.sp, color = Palette.text, fontWeight = FontWeight.Bold)
        Text("OpenOSC 中文上位机 · ZT703S / ZT706S", fontSize = 12.sp, color = Palette.textDim)
        Spacer(Modifier.height(28.dp))

        when (state) {
            is ConnectionState.Connecting -> {
                val c = state as ConnectionState.Connecting
                Text("正在连接 ${c.what} …", color = Palette.accent, fontSize = 14.sp)
                Spacer(Modifier.height(16.dp))
            }
            is ConnectionState.Failed -> {
                val f = state as ConnectionState.Failed
                Box(Modifier.fillMaxWidth().background(Palette.error.copy(alpha = 0.1f), RoundedCornerShape(8.dp))
                    .border(1.dp, Palette.error.copy(alpha = 0.4f), RoundedCornerShape(8.dp)).padding(12.dp)) {
                    Text("连接失败：${f.message}", color = Palette.error, fontSize = 13.sp)
                }
                Spacer(Modifier.height(16.dp))
            }
            else -> Unit
        }

        SectionTitle("选择连接方式")
        ConnectCard(title = "演示模式", subtitle = "无需硬件，模拟 ZT703S 体验全部功能",
            glyph = ">", color = Palette.accent) { vm.connectDemo() }
        Spacer(Modifier.height(10.dp))
        ConnectCard(title = "USB-C 连接", subtitle = "OTG 数据线直连万用表（免驱动）",
            glyph = "USB", color = Palette.ch2) { vm.connectUsb() }
        Spacer(Modifier.height(10.dp))

        Box(Modifier.fillMaxWidth().background(Palette.surface, RoundedCornerShape(12.dp))
            .border(1.dp, Palette.border, RoundedCornerShape(12.dp)).padding(14.dp)) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("~", fontSize = 18.sp, color = Palette.ch2)
                    Spacer(Modifier.width(8.dp))
                    Text("Wi-Fi 连接", fontSize = 15.sp, color = Palette.text, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(6.dp))
                Text("无线模块 SCPI 端口（默认 192.168.4.1:5025）", fontSize = 11.sp, color = Palette.textDim)
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AddressField("地址", host, Modifier.weight(2f)) { host = it }
                    Spacer(Modifier.width(8.dp))
                    AddressField("端口", port, Modifier.weight(1f)) { port = it }
                }
                Spacer(Modifier.height(10.dp))
                ActionButton("连接", { vm.connectWifi(host, port.toIntOrNull() ?: 5025) },
                    Modifier.fillMaxWidth(), active = true)
            }
        }

        Spacer(Modifier.height(24.dp))
        SectionTitle("连接日志")
        Box(Modifier.fillMaxWidth().background(Palette.surface, RoundedCornerShape(8.dp))
            .border(1.dp, Palette.border, RoundedCornerShape(8.dp)).padding(12.dp)
            .height(140.dp)) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (log.isEmpty()) Text("（暂无日志）", color = Palette.textDim, fontSize = 11.sp)
                log.takeLast(30).forEach { line ->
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
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun ConnectCard(title: String, subtitle: String, glyph: String, color: androidx.compose.ui.graphics.Color,
                        onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().background(Palette.surface, RoundedCornerShape(12.dp))
        .border(1.dp, Palette.border, RoundedCornerShape(12.dp))
        .clickable { onClick() }.padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).background(color.copy(alpha = 0.15f), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center) {
                Text(glyph, fontSize = 20.sp, color = color)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 15.sp, color = Palette.text, fontWeight = FontWeight.Bold)
                Text(subtitle, fontSize = 11.sp, color = Palette.textDim)
            }
            Text("›", fontSize = 24.sp, color = Palette.textDim)
        }
    }
}

@Composable
private fun AddressField(label: String, value: String, modifier: Modifier = Modifier,
                         onChange: (String) -> Unit) {
    Column(modifier) {
        Text(label, fontSize = 10.sp, color = Palette.textDim)
        Box(Modifier.fillMaxWidth().background(Palette.surface2, RoundedCornerShape(6.dp))
            .border(1.dp, Palette.border, RoundedCornerShape(6.dp)).padding(horizontal = 10.dp, vertical = 8.dp)) {
            androidx.compose.foundation.text.BasicTextField(
                value = value, onValueChange = onChange, singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp, color = Palette.text,
                    fontFamily = FontFamily.Monospace)
            )
        }
    }
}
