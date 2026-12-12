package cn.openscope.meter.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import cn.openscope.meter.AppViewModel
import cn.openscope.meter.ConnectionState
import cn.openscope.meter.Instrument

enum class Tab(val label: String, val glyph: String) {
    SCOPE("示波器", "∿"), METER("万用表", "Ω"),
    GENERATOR("信号源", "≈"), TOOLS("工具", "⚙")
}

@Composable
fun AppRoot(vm: AppViewModel) {
    val connection by vm.connection.collectAsState()
    var tab by remember { mutableStateOf(Tab.SCOPE) }
    val connected = connection is ConnectionState.Connected && vm.scopeEngine != null

    // zoyi_gui 行为：页面对应仪表模式。USB 下切换模式会让仪表重启链路，
    // 由 AppViewModel 发送 SYST:MODE 并等待重新枚举；无线/并行会话则直接切模式。
    val instrument = when (tab) {
        Tab.SCOPE -> Instrument.SCOPE
        Tab.METER -> Instrument.METER
        Tab.GENERATOR -> Instrument.GENERATOR
        Tab.TOOLS -> null
    }
    LaunchedEffect(tab, connected) {
        if (connected) instrument?.let { vm.setInstrument(it) }
    }
    val switching by vm.switching.collectAsState()

    if (!connected) {
        ConnectScreen(vm)
        return
    }

    Scaffold(
        containerColor = Palette.background,
        bottomBar = {
            NavigationBar(containerColor = Palette.surface) {
                for (t in Tab.entries) {
                    NavigationBarItem(
                        selected = t == tab,
                        onClick = { tab = t },
                        icon = { Text(t.glyph, fontSize = 20.sp, fontWeight = FontWeight.Bold) },
                        label = { Text(t.label, fontSize = 11.sp) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Palette.accent,
                            selectedTextColor = Palette.accent,
                            indicatorColor = Palette.accent.copy(alpha = 0.16f),
                            unselectedIconColor = Palette.textDim,
                            unselectedTextColor = Palette.textDim,
                        )
                    )
                }
            }
        }
    ) { inner ->
        Box(Modifier.fillMaxSize().padding(inner)) {
            when (tab) {
                Tab.SCOPE -> ScopeScreen(vm)
                Tab.METER -> MeterScreen(vm)
                Tab.GENERATOR -> GeneratorScreen(vm)
                Tab.TOOLS -> ToolsScreen(vm)
            }
            switching?.let { msg ->
                Box(Modifier.fillMaxSize().background(Palette.background.copy(alpha = 0.85f)),
                    contentAlignment = Alignment.Center) {
                    Text(msg, color = Palette.accent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
