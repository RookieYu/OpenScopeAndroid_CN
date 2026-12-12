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
import androidx.compose.runtime.DisposableEffect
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

enum class Tab(val label: String, val glyph: String) {
    SCOPE("示波器", "∿"), METER("万用表", "Ω"),
    GENERATOR("信号源", "≈"), TOOLS("工具", "⚙")
}

@Composable
fun AppRoot(vm: AppViewModel) {
    val connection by vm.connection.collectAsState()
    var tab by remember { mutableStateOf(Tab.SCOPE) }
    val connected = connection is ConnectionState.Connected && vm.scopeEngine != null

    // 进入万用表页时启动 DMM（发送 SYST:PAR ON 打开并行模式）。
    // 真机若停留在示波器 profile，DMM:CONF 档位命令会返回 -113；必须先开并行模式。
    DisposableEffect(tab, connected) {
        if (connected && tab == Tab.METER) vm.startMeter()
        onDispose {
            if (tab == Tab.METER) vm.stopMeter()
        }
    }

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
        }
    }
}
