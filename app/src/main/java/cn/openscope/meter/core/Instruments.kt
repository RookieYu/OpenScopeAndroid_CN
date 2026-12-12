package cn.openscope.meter.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// ---------------------------------------------------------------------- 示波器引擎

/** 示波器采集循环，独立于界面。每帧用 WAV:SNAP + WAV:FRAM? 一次取回双通道数据。 */
class ScopeEngine(private val session: ScpiSession, private val scope: CoroutineScope) {
    private val _info = MutableStateFlow<DeviceInfo?>(null)
    private val _settings = MutableStateFlow<ScopeSettings?>(null)
    private val _status = MutableStateFlow<ScopeStatus?>(null)
    private val _frame = MutableStateFlow<Frame?>(null)
    private val _record = MutableStateFlow<Frame?>(null)
    private val _meas = MutableStateFlow<Measurements?>(null)
    private val _running = MutableStateFlow(false)
    private val _fps = MutableStateFlow(0.0)

    val info: StateFlow<DeviceInfo?> = _info
    val settings: StateFlow<ScopeSettings?> = _settings
    val status: StateFlow<ScopeStatus?> = _status
    val frame: StateFlow<Frame?> = _frame
    val record: StateFlow<Frame?> = _record
    val measurements: StateFlow<Measurements?> = _meas
    val running: StateFlow<Boolean> = _running
    val fps: StateFlow<Double> = _fps

    @Volatile var pointsCap: Int = 2048
        set(value) { field = value.coerceIn(256, 16384); windowDirty = true }
    @Volatile var firmwareMeasurements = false

    @Volatile private var windowDirty = true
    @Volatile private var settingsDirty = true
    @Volatile private var deepFetched = false
    private var loopJob: Job? = null
    private var controlJob: Job? = null
    private val controls = Channel<Control>(Channel.UNLIMITED)
    private var lastSettingsMs = 0L
    private var lastStatusMs = 0L
    private var lastMeasMs = 0L
    private var lastSeq = -1L
    private var deepSeq = -1L
    private var lastSeqCheckMs = 0L

    private sealed class Control {
        class Cmd(val text: String, val affectsWindow: Boolean = true) : Control()
    }

    fun start() {
        if (loopJob?.isActive == true) return
        controlJob = scope.launch { controlLoop() }
        loopJob = scope.launch {
            try {
                connect()
                _running.value = true
                acquisitionLoop()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                session.note("! 采集停止: ${e.message}")
            } finally {
                _running.value = false
            }
        }
    }

    fun stop() {
        loopJob?.cancel(); controlJob?.cancel()
        loopJob = null; controlJob = null
        _running.value = false
    }

    // ------------------------------------------------------------------ 控制命令

    private fun send(cmd: String, affectsWindow: Boolean = true) {
        controls.trySend(Control.Cmd(cmd, affectsWindow))
    }

    fun run() { send("RUN"); _status.value = _status.value?.copy(triggerState = "RUN") ?: ScopeStatus("RUN"); deepFetched = false }
    fun stopAcq() = send("STOP")
    fun single() { send("SING"); deepFetched = false }
    fun autoSetup() = send("AUT")
    fun force() {
        if (_status.value?.stopped == true) return
        send("TFOR", affectsWindow = false)
    }

    fun setTimeScale(s: Double) {
        val v = Ladders.nearestTime(s).coerceIn(1e-8, 20.0)
        optimistic { it.copy(timeScale = v) }
        send("TIM:SCAL ${Units.scpi(v)}")
    }
    fun stepTimeScale(dir: Int) {
        val cur = _settings.value?.timeScale ?: return
        setTimeScale(Ladders.step125(cur, dir))
    }
    fun setTriggerPosition(pct: Double) {
        val p = pct.coerceIn(0.0, 100.0)
        optimistic { it.copy(triggerPosition = p, timeOffset = (0.5 - p / 100.0) * 10.0 * it.timeScale) }
        send("TRIG:POS ${Units.scpi((p * 10).roundToInt() / 10.0)}")
    }
    fun setChannelEnabled(ch: Int, on: Boolean) {
        optimisticChannel(ch) { it.copy(enabled = on) }
        send("CHAN$ch:DISP ${if (on) "ON" else "OFF"}")
    }
    fun setChannelScale(ch: Int, v: Double) {
        optimisticChannel(ch) { it.copy(scale = v) }
        send("CHAN$ch:SCAL ${Units.scpi(v)}", affectsWindow = false)
    }
    fun stepChannelScale(ch: Int, dir: Int) {
        val cur = _settings.value?.channel(ch)?.scale ?: return
        setChannelScale(ch, Ladders.step125(cur, dir))
    }
    fun setChannelOffset(ch: Int, v: Double) {
        val scale = _settings.value?.channel(ch)?.scale ?: 1.0
        val c = v.coerceIn(-4 * scale, 4 * scale)
        optimisticChannel(ch) { it.copy(offset = c) }
        send("CHAN$ch:OFFS ${Units.scpi(c)}", affectsWindow = false)
    }
    fun setCoupling(ch: Int, ac: Boolean) {
        optimisticChannel(ch) { it.copy(acCoupled = ac) }
        send("CHAN$ch:COUP ${if (ac) "AC" else "DC"}", affectsWindow = false)
    }
    fun setProbe(ch: Int, factor: Double) {
        optimisticChannel(ch) { it.copy(probe = factor) }
        send("CHAN$ch:PROB ${Units.scpi(factor)}", affectsWindow = false)
    }
    fun setTriggerSource(ch: Int) {
        optimistic { it.copy(triggerSource = ch) }
        send("TRIG:EDGE:SOUR CHAN$ch", affectsWindow = false)
    }
    fun setTriggerSlope(rising: Boolean) {
        optimistic { it.copy(triggerRising = rising) }
        send("TRIG:EDGE:SLOP ${if (rising) "POS" else "NEG"}", affectsWindow = false)
    }
    fun setTriggerLevel(v: Double) {
        optimistic { it.copy(triggerLevel = v) }
        send("TRIG:EDGE:LEV ${Units.scpi(v)}", affectsWindow = false)
    }
    fun setNoiseReject(on: Boolean) {
        optimistic { it.copy(noiseReject = on) }
        send("TRIG:EDGE:NREJ ${if (on) 1 else 0}", affectsWindow = false)
    }
    fun setTriggerMode(mode: String) {
        optimistic { it.copy(triggerMode = mode) }
        send("TRIG:MODE $mode", affectsWindow = false)
    }
    fun setMemoryDepth(points: Int) = send("ACQ:MDEP $points")

    private fun optimistic(change: (ScopeSettings) -> ScopeSettings) {
        _settings.value?.let { _settings.value = change(it) }
    }
    private fun optimisticChannel(ch: Int, change: (ChannelSettings) -> ChannelSettings) {
        optimistic { s -> s.copy(channels = s.channels.mapIndexed { i, c -> if (i == ch - 1) change(c) else c }) }
    }

    private suspend fun controlLoop() {
        val pending = ArrayDeque<Control>()
        while (true) {
            if (pending.isEmpty()) pending.addLast(controls.receive())
            while (true) pending.addLast(controls.tryReceive().getOrNull() ?: break)
            val c = pending.removeFirst()
            try {
                when (c) {
                    is Control.Cmd -> {
                        session.command(c.text, checkError = true)
                        settingsDirty = true
                        if (c.affectsWindow) windowDirty = true
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                session.note("! 命令 '${(c as Control.Cmd).text}' 失败: ${e.message}")
            }
        }
    }

    // ------------------------------------------------------------------ 采集

    private suspend fun connect() {
        val idn = session.query("*IDN?") ?: throw IllegalStateException("*IDN? 无应答")
        val cap = session.query("SYST:CAP?")
        _info.value = Parsers.parseDeviceInfo(idn, cap)
        // 固件若声明支持 MEAS，则周期性读取板载测量结果（频率/峰峰值/有效值等）
        firmwareMeasurements = !cap.isNullOrEmpty() && cap.contains("MEAS", ignoreCase = true)
        session.note(". 已连接: $idn")
        session.command("*CLS")
        readSettings()
        readStatus()
        val peak = session.query("WAV:POIN:MODE?")?.let { it != "NAN" } ?: false
        session.commands(buildList {
            add("WAV:MODE RAW"); add("WAV:FORM BYTE")
            if (peak) add("WAV:POIN:MODE PEAK")
        })
        windowDirty = true
        deepFetched = false
    }

    private suspend fun readSettings() {
        var line = session.query("ACQ:SETT?")
        if (line == null || line == "NAN") {
            line = Parsers.SETTINGS_FIELDS.map { session.query(it) ?: "NAN" }.joinToString("|")
        }
        Parsers.parseSettings(line)?.let { s ->
            val old = _settings.value
            _settings.value = s
            lastSettingsMs = now()
            settingsDirty = false
            if (old == null || old.timeScale != s.timeScale || old.triggerPosition != s.triggerPosition ||
                old.memoryDepth != s.memoryDepth || old.channel(1).enabled != s.channel(1).enabled ||
                old.channel(2).enabled != s.channel(2).enabled) {
                windowDirty = true
                deepFetched = false
            }
        }
    }

    private suspend fun readStatus() {
        var line = session.query("ACQ:STAT?")
        if (line == null || line == "NAN") {
            line = Parsers.STATUS_FIELDS.map { session.query(it) ?: "NAN" }.joinToString("|")
        }
        val prevStopped = _status.value?.stopped ?: false
        Parsers.parseStatus(line)?.let {
            _status.value = it
            lastStatusMs = now()
            if (prevStopped && !it.stopped) deepFetched = false
        }
    }

    private suspend fun readRecordInfo(): RecordInfo? {
        session.command("WAV:POIN 0")
        val pre = session.query("WAV:PRE?")?.let { Preamble.parse(it) } ?: return null
        val start = pre.xorig
        return RecordInfo(pre.points, pre.xinc, start)
    }

    data class RecordInfo(val count: Int, val sampleInterval: Double, val start: Double)

    private suspend fun applyWindow(): Boolean {
        val s = _settings.value ?: return false
        val rec = readRecordInfo() ?: return false
        val screenN = if (rec.sampleInterval > 0) (10.0 * s.timeScale / rec.sampleInterval) else rec.count.toDouble()
        val n = screenN.coerceIn(1.0, rec.count.toDouble()).toInt()
        val posFrac = (s.triggerPosition / 100.0).coerceIn(0.0, 1.0)
        val firstWin = 1 + (posFrac * (rec.count - n)).roundToInt()
        var margin = n / 2
        if (n + 2 * margin > pointsCap) margin = maxOf(16, (pointsCap - n) / 2)
        val first = (firstWin - margin).coerceIn(1, rec.count)
        val last = (firstWin + n - 1 + margin).coerceIn(first, rec.count)
        val count = last - first + 1
        val points = if (count <= pointsCap) 0 else pointsCap
        session.commands(listOf("WAV:STAR $first", "WAV:STOP $last", "WAV:POIN $points"))
        windowDirty = false
        return true
    }

    private suspend fun acquisitionLoop() {
        var frames = 0
        var rateClock = now()
        while (currentCoroutineContext().isActive) {
            val t0 = now()
            if (settingsDirty || t0 - lastSettingsMs > 1200) readSettings()
            if (t0 - lastStatusMs > 400) readStatus()

            val stopped = _status.value?.stopped == true
            if (stopped) {
                if (!deepFetched) deepFetched = deepFetch()
                else {
                    delay(150)
                    if (deepSeq >= 0 && now() - lastSeqCheckMs > 500) {
                        lastSeqCheckMs = now()
                        val seq = session.query("ACQ:FRAM?")?.toDoubleOrNull()?.toLong()
                        if (seq != null && seq > 0 && seq != deepSeq) deepFetched = false
                    }
                }
                /* 停在 STOP 时也要定期刷新测量值 */
                if (firmwareMeasurements && now() - lastMeasMs > 500) { lastMeasMs = now(); fetchMeasurements() }
                continue
            }

            if (windowDirty) { if (!applyWindow()) { delay(200); continue } }
            val data = session.queryBlock("WAV:FRAM?", 8000L, before = listOf("WAV:SNAP"))
            if (data == null) { delay(40); windowDirty = true; continue }
            val f = Parsers.parseFrameBlock(data) ?: run { windowDirty = true; continue }
            if (f.seq != lastSeq) { lastSeq = f.seq; _frame.value = f; frames++ }

            if (firmwareMeasurements && now() - lastMeasMs > 500) { lastMeasMs = now(); fetchMeasurements() }

            val n = now()
            if (n - rateClock >= 1000) {
                _fps.value = frames * 1000.0 / (n - rateClock)
                frames = 0; rateClock = n
            }
            val spent = now() - t0
            if (spent < 16) delay(16 - spent)
        }
    }

    private suspend fun deepFetch(): Boolean {
        deepSeq = session.query("ACQ:FRAM?")?.toDoubleOrNull()?.toLong() ?: -1L
        val rec = readRecordInfo() ?: return false
        val enabled = _settings.value?.channels?.count { it.enabled } ?: 2
        val budget = 65536 / maxOf(1, enabled)
        val points = if (rec.count <= budget) 0 else budget
        session.commands(listOf("WAV:STAR 1", "WAV:STOP ${rec.count}", "WAV:POIN $points"))
        val data = session.queryBlock("WAV:FRAM?", 15000L, before = listOf("WAV:SNAP")) ?: return false
        val f = Parsers.parseFrameBlock(data, FrameKind.RECORD) ?: return false
        _record.value = f
        _frame.value = f
        return true
    }

    private suspend fun fetchMeasurements() {
        val ch = _settings.value?.triggerSource ?: 1
        session.command("WAV:SOUR CHAN$ch")
        session.query("WAV:MEAS? SCR")?.let { Parsers.parseMeasurements(it)?.let { m -> _meas.value = m } }
    }

    private fun now() = System.currentTimeMillis()
}

// ---------------------------------------------------------------------- 万用表控制

class MeterControl(private val session: ScpiSession, private val scope: CoroutineScope) {
    private val _reading = MutableStateFlow<MeterReading?>(null)
    private val _history = MutableStateFlow<List<Double>>(emptyList())
    private val _error = MutableStateFlow<String?>(null)
    private val _rel = MutableStateFlow<Double?>(null)
    private val _hold = MutableStateFlow(false)

    val reading: StateFlow<MeterReading?> = _reading
    val history: StateFlow<List<Double>> = _history
    val error: StateFlow<String?> = _error
    val rel: StateFlow<Double?> = _rel
    val hold: StateFlow<Boolean> = _hold

    private var job: Job? = null
    @Volatile private var parallelReady = false

    fun start(intervalMs: Long = 250) {
        if (job?.isActive == true) return
        parallelReady = false
        job = scope.launch {
            try {
                // 真机在示波器 profile 下，DMM:CONF 会返回 -113。必须先开启并行模式，
                // 让万用表与信号源在同一会话中可用（原项目进入万用表页时也这样做）。
                session.command("SYST:PAR ON", checkError = true)
                // 确认固件已锁定并行模式；ZT703S 从 DMM profile 开启时可能重新枚举，
                // 这里用 SYST:PAR? 读回，未就绪则重试（最多约 3 秒）。
                var tries = 0
                while (isActive && tries < 10 && session.query("SYST:PAR?")?.trim() != "1") {
                    tries++
                    delay(300)
                }
                parallelReady = session.query("SYST:PAR?")?.trim() == "1"
                while (isActive) {
                    val fnName = session.query("DMM:FUNC?")
                    val raw = session.query("DMM:MEAS?")
                    val v = Parsers.num(raw)
                    val overload = v != null && v >= 1e8
                    val func = Parsers.meterFunction(fnName)
                    _reading.value = MeterReading(func, if (overload) null else v, overload, fnName?.trim()?.trim('"') ?: "")
                    if (v != null && !overload && !_hold.value) {
                        _history.value = (_history.value + v).takeLast(300)
                    }
                    delay(intervalMs)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { _error.value = e.message }
        }
    }

    fun stop() { job?.cancel(); job = null; parallelReady = false }

    /** 等待并行模式就绪；尚未启动 meter 时先启动它。 */
    private suspend fun ensureReady(): Boolean {
        if (job?.isActive != true) start()
        repeat(40) { if (parallelReady) return true; delay(100) }
        return parallelReady
    }

    fun select(fn: MeterFunction) {
        _history.value = emptyList()
        _rel.value = null
        // 固件拒绝远程切换到温度档（-221），只能由仪表自身的档位旋钮选择，App 跟随显示。
        if (fn == MeterFunction.TEMP) {
            _error.value = "温度档请在仪表上用档位旋钮选择，本 App 会跟随显示。"
            return
        }
        scope.launch {
            if (!ensureReady()) {
                _error.value = "万用表未就绪：无法开启并行模式，请检查连接后重试。"
                return@launch
            }
            val errs = session.operation(fn.configure)
            if (errs.isNotEmpty()) {
                _error.value = "${fn.label}: ${errs.first()}"
            } else {
                _error.value = null
                // 档位切换后主动刷新一次读数，避免界面停留在旧档位
                session.query("DMM:FUNC?")?.let { name ->
                    val v = Parsers.num(session.query("DMM:MEAS?"))
                    _reading.value = MeterReading(
                        Parsers.meterFunction(name), v, v != null && v >= 1e8,
                        name.trim().trim('"'))
                }
            }
        }
    }
    fun autoRange() { scope.launch { if (ensureReady()) session.operation("DMM:AUTO") } }
    fun range(index: Int) { scope.launch { if (ensureReady()) session.operation("DMM:RANG $index") } }
    fun setRelative() { _reading.value?.value?.let { _rel.value = it } }
    fun clearRelative() { _rel.value = null }
    fun toggleHold() {
        _hold.value = !_hold.value
        if (_hold.value) _history.value = emptyList()
    }
    fun clearError() { _error.value = null }
}

// ---------------------------------------------------------------------- 信号源控制

class GeneratorControl(private val session: ScpiSession, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(GenState())
    private val _voltsMode = MutableStateFlow<Boolean?>(null)
    private val _message = MutableStateFlow<String?>(null)
    val state: StateFlow<GenState> = _state
    val voltsMode: StateFlow<Boolean?> = _voltsMode
    val message: StateFlow<String?> = _message

    private suspend fun detectVolts(): Boolean {
        _voltsMode.value?.let { return it }
        val cap = session.query("SYST:CAP?") ?: return false
        val gen = Regex("(?:^|,)GEN=([A-Z]+)").find(cap.uppercase())?.groupValues?.get(1)
        val volts = gen?.let { it != "DAC" } ?: !Regex("MODEL=[^,]*703").containsMatchIn(cap.uppercase())
        _voltsMode.value = volts
        return volts
    }

    fun refresh() { scope.launch {
        val volts = detectVolts()
        val shape = GenShape.parse(session.query("SOUR:FUNC?")) ?: _state.value.shape
        val freq = Parsers.num(session.query("SOUR:FREQ?")) ?: _state.value.frequency
        val amp = if (volts) Parsers.num(session.query("SOUR:VOLT?")) else null
        val duty = Parsers.num(session.query("SOUR:PULS:DCYC?"))
        val out = Parsers.bool(session.query("OUTP?")) ?: false
        val level = if (!volts) session.query("SOUR:LEV:PROF?")?.trim()?.trim('"')?.take(4)?.uppercase() else null
        _state.value = GenState(shape, freq, amp, duty, out, level)
    } }

    fun setShape(shape: GenShape) = set(shape, "SOUR:FUNC ${shape.scpi}") { copy(shape = shape) }
    fun setFrequency(hz: Double) = set(null, "SOUR:FREQ ${Units.scpi(hz)}") { copy(frequency = hz) }
    fun setAmplitude(v: Double) = set(null, "SOUR:VOLT ${Units.scpi(v)}") { copy(amplitude = v) }
    fun setDuty(pct: Double) = set(null, "SOUR:PULS:DCYC ${Units.scpi(pct)}") { copy(duty = pct) }
    fun setOutput(on: Boolean) = set(null, "OUTP ${if (on) "ON" else "OFF"}") { copy(output = on) }
    fun setLevel(profile: String) = set(null, "SOUR:LEV:PROF $profile") { copy(level = profile) }

    private fun set(
        shape: GenShape?, cmd: String, change: GenState.() -> GenState
    ) {
        _state.value = _state.value.change()
        scope.launch {
            val errs = session.commandResult(cmd)
            _message.value = errs.firstOrNull()?.let { "$cmd：$it（仪表保留了原设置）" }
            refresh()
        }
    }

    fun clearMessage() { _message.value = null }
}
