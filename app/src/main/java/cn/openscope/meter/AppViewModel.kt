package cn.openscope.meter

import android.app.Application
import android.content.Context
import android.hardware.usb.UsbManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cn.openscope.meter.core.DemoTransport
import cn.openscope.meter.core.GeneratorControl
import cn.openscope.meter.core.LinkClosedException
import cn.openscope.meter.core.MeterControl
import cn.openscope.meter.core.UsbPermission
import cn.openscope.meter.core.ScopeEngine
import cn.openscope.meter.core.ScpiSession
import cn.openscope.meter.core.TcpTransport
import cn.openscope.meter.core.Transport
import cn.openscope.meter.core.UsbTransport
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

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val _connection = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val connection: StateFlow<ConnectionState> = _connection

    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log

    private val _scpiResult = MutableStateFlow("")
    val scpiResult: StateFlow<String> = _scpiResult

    private var session: ScpiSession? = null
    private var currentTransport: Transport? = null

    @Volatile var scopeEngine: ScopeEngine? = null
        private set
    @Volatile var meter: MeterControl? = null
        private set
    @Volatile var generator: GeneratorControl? = null
        private set

    init { appendLog("就绪。请选择连接方式。") }

    fun connectDemo() {
        connect("演示模式", true) { DemoTransport() }
    }

    fun connectWifi(host: String, port: Int = 5025) {
        val h = host.trim().ifEmpty { "192.168.4.1" }
        connect("Wi-Fi $h:$port", false) { TcpTransport.connect(h, port) }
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
            connect("USB ${device.productName ?: "OpenOSC"}", false) { UsbTransport.open(manager, device) }
        }
    }

    private fun connect(what: String, demo: Boolean, factory: suspend () -> Transport) {
        disconnect()
        _connection.value = ConnectionState.Connecting(what)
        viewModelScope.launch {
            try {
                val transport = factory()
                currentTransport = transport
                val s = ScpiSession(transport)
                session = s
                launch { s.log.collect { line -> appendLog(line) } }

                val eng = ScopeEngine(s, viewModelScope)
                val meterCtl = MeterControl(s, viewModelScope)
                val genCtl = GeneratorControl(s, viewModelScope)
                scopeEngine = eng
                meter = meterCtl
                generator = genCtl

                eng.start()
                if (demo) {
                    // 演示模式下同步启动万用表与信号源，便于直接体验
                    meterCtl.start()
                    genCtl.refresh()
                }
                _connection.value = ConnectionState.Connected(what, demo)
                appendLog(". 连接成功：$what")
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

    fun disconnect() {
        scopeEngine?.stop()
        meter?.stop()
        session?.close()
        session = null
        currentTransport = null
        scopeEngine = null
        meter = null
        generator = null
        _connection.value = ConnectionState.Disconnected
    }

    fun startMeter() { meter?.start() }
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

    private fun appendLog(line: String) {
        _log.value = (_log.value + line).takeLast(150)
    }

    fun clearLog() { _log.value = emptyList() }

    override fun onCleared() {
        disconnect()
        super.onCleared()
    }
}
