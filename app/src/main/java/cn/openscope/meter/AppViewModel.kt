package cn.openscope.meter

import android.app.Application
import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cn.openscope.meter.core.DemoTransport
import cn.openscope.meter.core.GeneratorControl
import cn.openscope.meter.core.LinkClosedException
import cn.openscope.meter.core.MeterControl
import cn.openscope.meter.core.ScreenControl
import cn.openscope.meter.core.ScpiSession
import cn.openscope.meter.core.ScopeEngine
import cn.openscope.meter.core.TcpTransport
import cn.openscope.meter.core.Transport
import cn.openscope.meter.core.UsbPermission
import cn.openscope.meter.core.UsbTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

sealed class ConnectionState {
    data object Disconnected : ConnectionState()
    data class Connecting(val what: String) : ConnectionState()
    data class Connected(val what: String, val demo: Boolean) : ConnectionState()
    data class Failed(val message: String) : ConnectionState()
}

/** 与固件 SYST:MODE 一致。 */
enum class InstrumentMode(val scpi: String, val label: String) {
    SCOP("SCOP", "示波器"), DMM("DMM", "万用表"), GEN("GEN", "信号源");

    companion object {
        fun parse(s: String?): InstrumentMode? = when (s?.trim()?.uppercase()?.take(3)) {
            "SCOP" -> SCOP
            "DMM" -> DMM
            "GEN" -> GEN
            else -> null
        }
    }
}

enum class Instrument { SCOPE, METER, GENERATOR }

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val _connection = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val connection: StateFlow<ConnectionState> = _connection

    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log

    private val _scpiResult = MutableStateFlow("")
    val scpiResult: StateFlow<String> = _scpiResult

    private val _mode = MutableStateFlow(InstrumentMode.SCOP)
    val mode: StateFlow<InstrumentMode> = _mode

    private val _parallel = MutableStateFlow(false)
    val parallel: StateFlow<Boolean> = _parallel

    private val _switching = MutableStateFlow<String?>(null)
    val switching: StateFlow<String?> = _switching

    private var session: ScpiSession? = null
    private var currentTransport: Transport? = null
    private var usbDeviceName: String? = null

    @Volatile var scopeEngine: ScopeEngine? = null
        private set
    @Volatile var meter: MeterControl? = null
        private set
    @Volatile var generator: GeneratorControl? = null
        private set
    @Volatile var screen: ScreenControl? = null
        private set

    private var demo = false

    init { appendLog("就绪。请选择连接方式。") }

    fun connectDemo() = connect("演示模式", true, factory = { DemoTransport() })

    fun connectWifi(host: String, port: Int = 5025) {
        val h = host.trim().ifEmpty { "192.168.4.1" }
        connect("Wi-Fi $h:$port", false, factory = { TcpTransport.connect(h, port) })
    }

    fun connectUsb() {
        val app = getApplication<Application>()
        val manager = app.getSystemService(Context.USB_SERVICE) as UsbManager
        val device = UsbTransport.findDevice(manager)
        if (device == null) {
            _connection.value = ConnectionState.Failed(
                "未找到 ZOYI 示波万用表（USB-C）。请确认已用 OTG 线连接，并在手机上允许访问该设备。")
            appendLog("! 未发现 USB 设备")
            return
        }
        viewModelScope.launch {
            if (!UsbPermission.request(app, manager, device)) {
                _connection.value = ConnectionState.Failed("USB 权限被拒绝，请在弹出的对话框中允许访问设备。")
                appendLog("! USB 权限被拒绝")
                return@launch
            }
            connect("USB ${device.productName ?: "OpenOSC"}", false,
                { UsbTransport.open(manager, device) }, device.deviceName)
        }
    }

    private fun connect(
        what: String, demo: Boolean, factory: suspend () -> Transport,
        deviceName: String? = null, expectedMode: InstrumentMode? = null,
    ) {
        disconnect()
        _connection.value = ConnectionState.Connecting(what)
        viewModelScope.launch {
            try {
                val transport = factory()
                currentTransport = transport
                val s = ScpiSession(transport)
                session = s
                usbDeviceName = deviceName
                launch { s.log.collect { line -> appendLog(line) } }

                val eng = ScopeEngine(s, viewModelScope)
                val meterCtl = MeterControl(s, viewModelScope)
                val genCtl = GeneratorControl(s, viewModelScope)
                val screenCtl = ScreenControl(s, viewModelScope)
                scopeEngine = eng
                meter = meterCtl
                generator = genCtl
                screen = screenCtl

                val mode = if (demo) (expectedMode ?: InstrumentMode.SCOP) else detectMode(s, expectedMode)
                val parallel = if (demo) false else
                    (s.query("SYST:PAR?", 1500L)?.trim() == "1")
                _parallel.value = parallel
                meterCtl.setPrefixed(parallel)
                activate(mode)
                _connection.value = ConnectionState.Connected(what, demo)
                appendLog(". 连接成功：$what · ${mode.label}${if (parallel) " · 并行会话" else ""}")
                // 真机连接后自动熄灭仪表屏幕（固件原生 SYST:SET "display.brightness",0）
                if (!demo) screenCtl.onConnected()
            } catch (e: LinkClosedException) {
                _connection.value = ConnectionState.Failed("连接中断：${e.message}")
                appendLog("! 连接中断：${e.message}")
            } catch (e: Exception) {
                val msg = e.message ?: e.javaClass.simpleName
                _connection.value = ConnectionState.Failed(msg)
                appendLog("! 连接失败：$msg")
            }
        }
    }

    private suspend fun detectMode(s: ScpiSession, expected: InstrumentMode?): InstrumentMode {
        val answer = s.query("SYST:MODE?", 2000L)?.trim()?.uppercase().orEmpty()
        return when {
            answer.startsWith("DMM") -> InstrumentMode.DMM
            answer.startsWith("GEN") -> InstrumentMode.GEN
            answer.startsWith("SCOP") -> InstrumentMode.SCOP
            else -> expected ?: InstrumentMode.SCOP
        }
    }

    private fun stopActive() {
        scopeEngine?.stop()
        meter?.stop()
    }

    /** 只启动当前模式对应的引擎；zoyi_gui：pump 仅在 SYST:MODE? 为 SCOP 时运行。 */
    private fun activate(mode: InstrumentMode) {
        stopActive()
        _mode.value = mode
        when (mode) {
            InstrumentMode.SCOP -> scopeEngine?.start()
            InstrumentMode.DMM -> meter?.start()
            InstrumentMode.GEN -> generator?.refresh()
        }
    }

    fun setInstrument(target: Instrument) {
        val mode = when (target) {
            Instrument.SCOPE -> InstrumentMode.SCOP
            Instrument.METER -> InstrumentMode.DMM
            Instrument.GENERATOR -> InstrumentMode.GEN
        }
        if (_connection.value !is ConnectionState.Connected) return
        if (_switching.value != null || _mode.value == mode) return
        if (_connection.value is ConnectionState.Connected && (_connection.value as ConnectionState.Connected).demo) {
            activate(mode)
            return
        }
        viewModelScope.launch { switchMode(mode) }
    }

    private suspend fun switchMode(mode: InstrumentMode) {
        _switching.value = "正在切换到${mode.label}…"
        appendLog(". $_switching")
        stopActive()
        val s = session
        if (s == null) { _switching.value = null; return }
        try {
            if (_parallel.value || currentTransport is TcpTransport) {
                // 无线或并行会话：一条链路覆盖全部模式，不需要重新枚举。
                s.command("SYST:MODE ${mode.scpi}")
                val actual = detectMode(s, null)
                activate(actual)
            } else {
                // USB 普通模式：模式切换会让仪表重启 USB 链路，写完后立刻关闭本链路并等待重新枚举。
                val old = usbDeviceName
                try { s.commandThenClose("SYST:MODE ${mode.scpi}") } catch (_: Exception) {}
                session = null
                currentTransport = null
                scopeEngine = null
                meter = null
                generator = null
                val app = getApplication<Application>()
                val manager = app.getSystemService(Context.USB_SERVICE) as UsbManager
                val device = waitForReenumeration(manager, old)
                if (device == null) {
                    _connection.value = ConnectionState.Failed("切换模式后未找到重新枚举的 USB 设备，请重新插拔后连接。")
                    appendLog("! 模式切换后 USB 未重新出现")
                    return
                }
                if (!UsbPermission.request(app, manager, device)) {
                    _connection.value = ConnectionState.Failed("USB 权限被拒绝，请在弹窗中允许访问设备。")
                    return
                }
                connect("USB ${device.productName ?: "OpenOSC"}", false,
                    { UsbTransport.open(manager, device) }, device.deviceName, mode)
                return
            }
        } catch (e: Exception) {
            _connection.value = ConnectionState.Failed("切换模式失败：${e.message}")
            appendLog("! 切换模式失败：${e.message}")
        } finally {
            _switching.value = null
        }
    }

    /** 先等旧设备消失，再等新设备出现；重枚举时 VID/PID 不变。 */
    private suspend fun waitForReenumeration(manager: UsbManager, oldName: String?): UsbDevice? {
        // 旧实现用 repeat { if (gone) return@repeat } —— return@repeat 只是 continue，
        // 导致即使设备早已消失也要空跑满 20×250ms（5 秒），切模式因此明显卡顿。
        if (oldName != null) {
            var waited = 0
            while (waited < 3000) {
                val now = UsbTransport.findDevice(manager)
                if (now == null || now.deviceName != oldName) break
                delay(100); waited += 100
            }
        }
        var waited = 0
        while (waited < 8000) {
            UsbTransport.findDevice(manager)?.let { return it }
            delay(100); waited += 100
        }
        return null
    }

    /** 打开/关闭并行会话（zoyi_gui“切换模式时保持链路”选项）。关闭后需重连。 */
    fun setParallel(enabled: Boolean) {
        val s = session ?: return
        viewModelScope.launch {
            try {
                s.command(if (enabled) "SYST:PAR ON" else "SYST:PAR OFF")
                val on = s.query("SYST:PAR?", 2000L)?.trim() == "1"
                _parallel.value = on
                meter?.setPrefixed(on)
                appendLog(if (on) ". 并行会话已开启" else ". 并行会话已关闭，请重新连接")
            } catch (e: Exception) {
                appendLog("! 并行会话设置失败：${e.message}")
            }
        }
    }

    fun disconnect() {
        val wasParallel = _parallel.value
        stopActive()
        if (wasParallel) {
            try { session?.note(". 断开连接") } catch (_: Exception) {}
        }
        session?.close()
        screen = null
        session = null
        currentTransport = null
        scopeEngine = null
        meter = null
        generator = null
        usbDeviceName = null
        _parallel.value = false
        _mode.value = InstrumentMode.SCOP
        _switching.value = null
        _connection.value = ConnectionState.Disconnected
    }

    /**
     * 用户主动断开：先把仪表屏幕亮度写回原值，再断开链路。
     * 必须在链路仍在时执行；物理拔线无此机会（固件无断开自动恢复逻辑）。
     */
    fun disconnectWithRestore() {
        val s = screen
        val current = session
        if (s == null || current == null || demo) { disconnect(); return }
        viewModelScope.launch {
            try { s.onDisconnect() } catch (_: Exception) {}
            disconnect()
        }
    }

    // 屏幕控制转发
    fun setScreenBlank(blank: Boolean) { screen?.setBlank(blank) }
    fun setAutoBlank(on: Boolean) { screen?.setAutoBlank(on) }

    // 兼容旧调用
    fun startMeter() = setInstrument(Instrument.METER)
    fun stopMeter() { meter?.stop() }
    fun refreshGenerator() { generator?.refresh() }

    /** SCPI 控制台：发送查询并把结果放到 [scpiResult]。 */
    fun scpiQuery(raw: String) {
        val cmd = raw.trim().ifEmpty { "*IDN?" }
        val s = session
        if (s == null) { _scpiResult.value = "未连接"; return }
        viewModelScope.launch {
            try {
                _scpiResult.value = s.query(if (cmd.endsWith("?")) cmd else "$cmd?") ?: "无应答 / 超时"
            } catch (e: Exception) {
                _scpiResult.value = "错误：${e.message}"
            }
        }
    }

    fun scpiCommand(raw: String) {
        val cmd = raw.trim()
        if (cmd.isEmpty()) return
        val s = session
        if (s == null) { _scpiResult.value = "未连接"; return }
        viewModelScope.launch {
            try {
                val errs = s.commandResult(cmd)
                _scpiResult.value = if (errs.isEmpty()) "已发送：$cmd" else "仪表报错：${errs.first()}"
            } catch (e: Exception) {
                _scpiResult.value = "错误：${e.message}"
            }
        }
    }

    private fun appendLog(line: String) { _log.value = (_log.value + line).takeLast(150) }
    fun clearLog() { _log.value = emptyList() }

    override fun onCleared() { disconnect(); super.onCleared() }
}
