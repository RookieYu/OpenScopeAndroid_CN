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
//
// 命令、轮询字段、波形块格式均照 ui-free 的 zoyi_gui core/framepump.cpp 实现：
// 逐字段查询状态、WAV:SNAP + WAV:FRAM? 取同一次采集的双通道块，
// 停机后用 WAV:SEQ? + WAV:DATA? 取整段记录。

/** 示波器采集循环，独立于界面。 */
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
    @Volatile private var deepFetched = false
    private var loopJob: Job? = null
    private var controlJob: Job? = null
    private val controls = Channel<String>(Channel.UNLIMITED)
    private val fieldValues = MutableList(SCOPE_POLL_FIELDS.size) { "NAN" }
    private var pollIndex = 0
    private var lastPollMs = 0L
    private var lastStatusMs = 0L
    private var lastMeasMs = 0L
    private var lastSeq = -1L
    private var deepSeq = -1L
    private var lastSeqCheckMs = 0L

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

    private fun send(cmd: String) { controls.trySend(cmd) }

    fun run() { send("RUN"); deepFetched = false }
    fun stopAcq() = send("STOP")
    fun single() { send("SING"); deepFetched = false }
    fun autoSetup() = send("AUT")
    fun force() = send("TFOR")

    fun setTimeScale(s: Double) {
        val v = Ladders.nearestTime(s).coerceIn(1e-8, 20.0)
        optimistic { it.copy(timeScale = v, timeOffset = (0.5 - it.triggerPosition / 100.0) * 10.0 * v) }
        send("TIM:SCAL ${Units.scpi(v)}")
        windowDirty = true
    }
    fun stepTimeScale(dir: Int) {
        val cur = _settings.value?.timeScale ?: return
        setTimeScale(Ladders.step125(cur, dir))
    }
    fun setTriggerPosition(pct: Double) {
        val p = pct.coerceIn(0.0, 100.0)
        optimistic { it.copy(triggerPosition = p, timeOffset = (0.5 - p / 100.0) * 10.0 * it.timeScale) }
        // zoyi_gui：TRIG:POS 与 TIM:OFFS 是同一个旋钮，改的是 TIM:OFFS。
        send("TIM:OFFS ${Units.scpi((0.5 - p / 100.0) * 10.0 * (_settings.value?.timeScale ?: 1.0))}")
        windowDirty = true
    }
    fun setChannelEnabled(ch: Int, on: Boolean) {
        optimisticChannel(ch) { it.copy(enabled = on) }
        send("CHAN$ch:DISP ${if (on) "ON" else "OFF"}")
        windowDirty = true
    }
    fun setChannelScale(ch: Int, v: Double) {
        optimisticChannel(ch) { it.copy(scale = v) }
        send("CHAN$ch:SCAL ${Units.scpi(v)}")
        windowDirty = true
    }
    fun stepChannelScale(ch: Int, dir: Int) {
        val cur = _settings.value?.channel(ch)?.scale ?: return
        setChannelScale(ch, Ladders.step125(cur, dir))
    }
    fun setChannelOffset(ch: Int, v: Double) {
        val scale = _settings.value?.channel(ch)?.scale ?: 1.0
        val c = v.coerceIn(-4 * scale, 4 * scale)
        optimisticChannel(ch) { it.copy(offset = c) }
        send("CHAN$ch:OFFS ${Units.scpi(c)}")
    }
    fun setCoupling(ch: Int, ac: Boolean) {
        optimisticChannel(ch) { it.copy(acCoupled = ac) }
        send("CHAN$ch:COUP ${if (ac) "AC" else "DC"}")
    }
    fun setProbe(ch: Int, factor: Double) {
        optimisticChannel(ch) { it.copy(probe = factor) }
        send("CHAN$ch:PROB ${Units.scpi(factor)}")
    }
    fun setTriggerSource(ch: Int) {
        optimistic { it.copy(triggerSource = ch) }
        send("TRIG:EDGE:SOUR CHAN$ch")
    }
    fun setTriggerSlope(rising: Boolean) {
        optimistic { it.copy(triggerRising = rising) }
        send("TRIG:EDGE:SLOP ${if (rising) "POS" else "NEG"}")
    }
    fun setTriggerLevel(v: Double) {
        optimistic { it.copy(triggerLevel = v) }
        send("TRIG:EDGE:LEV ${Units.scpi(v)}")
    }
    fun setNoiseReject(on: Boolean) {
        optimistic { it.copy(noiseReject = on) }
        send("TRIG:EDGE:NREJ ${if (on) 1 else 0}")
    }
    fun setTriggerMode(mode: String) {
        optimistic { it.copy(triggerMode = mode) }
        send("TRIG:MODE $mode")
    }
    fun setMemoryDepth(points: Int) { send("ACQ:MDEP $points"); windowDirty = true }

    private fun optimistic(change: (ScopeSettings) -> ScopeSettings) {
        _settings.value?.let { _settings.value = change(it) }
    }
    private fun optimisticChannel(ch: Int, change: (ChannelSettings) -> ChannelSettings) {
        optimistic { s -> s.copy(channels = s.channels.mapIndexed { i, c -> if (i == ch - 1) change(c) else c }) }
    }

    private suspend fun controlLoop() {
        while (currentCoroutineContext().isActive) {
            val cmd = controls.receive()
            try {
                session.commandResult(cmd)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                session.note("! 命令 '$cmd' 失败: ${e.message}")
            }
        }
    }

    // ------------------------------------------------------------------ 连接与状态

    private suspend fun connect() {
        val idn = session.query("*IDN?", 5000L) ?: throw IllegalStateException("*IDN? 无应答")
        val cap = session.query("SYST:CAP?", 3000L)
        _info.value = Parsers.parseDeviceInfo(idn, cap)
        firmwareMeasurements = !cap.isNullOrEmpty() && cap.contains("MEAS", ignoreCase = true)
        session.note(". 已连接: $idn")
        session.command("*CLS")
        val peak = session.query("WAV:POIN:MODE?")?.let { !it.equals("NAN", true) } ?: false
        val setup = mutableListOf("WAV:MODE RAW", "WAV:FORM BYTE")
        if (peak) setup += "WAV:POIN:MODE PEAK"
        session.commands(setup)
        readAllSettings()
        readStatus()
        windowDirty = true
        deepFetched = false
    }

    private suspend fun readAllSettings() {
        for (i in SCOPE_POLL_FIELDS.indices) {
            fieldValues[i] = session.query(SCOPE_POLL_FIELDS[i], 1200L) ?: "NAN"
        }
        publishSettings()
        lastPollMs = now()
    }

    /** 每帧间隙只问一个字段，一秒多轮完一圈；与 framepump 的轮询节拍一致。 */
    private suspend fun pollOneSetting() {
        val i = pollIndex++ % SCOPE_POLL_FIELDS.size
        val v = session.query(SCOPE_POLL_FIELDS[i], 1200L)
        if (v != null && v.isNotEmpty()) {
            fieldValues[i] = v.trim()
            publishSettings()
        }
        lastPollMs = now()
    }

    private fun publishSettings() {
        val s = scopeSettingsFrom(fieldValues)
        val old = _settings.value
        _settings.value = s
        if (old == null || old.timeScale != s.timeScale || old.triggerPosition != s.triggerPosition ||
            old.memoryDepth != s.memoryDepth || old.channel(1).enabled != s.channel(1).enabled ||
            old.channel(2).enabled != s.channel(2).enabled) {
            windowDirty = true
            deepFetched = false
        }
    }

    private suspend fun readStatus() {
        val state = session.query("TRIG:STAT?", 1500L)
        if (!state.isNullOrEmpty() && !state.equals("NAN", true)) {
            val prevStopped = _status.value?.stopped ?: false
            Parsers.parseStatus(state)?.let {
                _status.value = it.copy(sampleRate = Parsers.num(fieldValues[7]))
                if (prevStopped && !it.stopped) deepFetched = false
            }
        }
        lastStatusMs = now()
    }

    private suspend fun readRecordInfo(): RecordInfo? {
        session.command("WAV:POIN 0")
        val pre = session.query("WAV:PRE?", 4000L)?.let { Preamble.parse(it) } ?: return null
        return RecordInfo(pre.points, pre.xinc, pre.xorig)
    }

    data class RecordInfo(val count: Int, val sampleInterval: Double, val start: Double)

    /** 屏幕窗口：触发点在 POS% 处，两侧留半个屏幕余量给 sinc 重建。 */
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
        val points = if (last - first + 1 <= pointsCap) 0 else pointsCap
        val firstCh = if (s.channel(1).enabled) 1 else if (s.channel(2).enabled) 2 else 0
        if (firstCh == 0) return false
        session.commands(listOf(
            "WAV:SOUR CHAN$firstCh", "WAV:STAR $first", "WAV:STOP $last", "WAV:POIN $points"))
        // WAV:STAR? 作为屏障，确认窗口已生效。
        session.query("WAV:STAR?", 1500L)
        windowDirty = false
        return true
    }

    private suspend fun acquisitionLoop() {
        var frames = 0
        var rateClock = now()
        while (currentCoroutineContext().isActive) {
            val t0 = now()
            if (t0 - lastPollMs > 80) pollOneSetting()
            if (t0 - lastStatusMs > 400) readStatus()

            if (_status.value?.stopped == true) {
                if (!deepFetched) deepFetched = deepFetch()
                else {
                    delay(150)
                    if (deepSeq >= 0 && now() - lastSeqCheckMs > 500) {
                        lastSeqCheckMs = now()
                        val seq = session.query("WAV:SEQ?", 1500L)?.toDoubleOrNull()?.toLong()
                        if (seq != null && seq > 0 && seq != deepSeq) deepFetched = false
                    }
                }
                if (firmwareMeasurements && now() - lastMeasMs > 500) {
                    lastMeasMs = now(); fetchMeasurements()
                }
                continue
            }

            if (windowDirty && !applyWindow()) { delay(200); continue }
            val data = session.queryBlock("WAV:FRAM?", 8000L, before = listOf("WAV:SNAP"))
            if (data == null) { delay(40); windowDirty = true; continue }
            val f = Parsers.parseFrameBlock(data)
            if (f == null) { windowDirty = true; continue }
            // zoyi_gui frameDone() 每帧都 emit，seq 只用于识别新帧，不能当刷新门控。
            // 有些固件在连续采集时 seq 保持不变，旧逻辑会导致画面完全冻结、fps=0。
            lastSeq = f.seq
            _frame.value = f
            frames++

            if (firmwareMeasurements && now() - lastMeasMs > 500) {
                lastMeasMs = now(); fetchMeasurements()
            }

            val n = now()
            if (n - rateClock >= 1000) {
                _fps.value = frames * 1000.0 / (n - rateClock)
                frames = 0; rateClock = n
            }
            val spent = now() - t0
            if (spent < 16) delay(16 - spent)
        }
    }

    /** STOP 后整段记录：SNAP + SEQ? 确认已有帧，再逐通道 STAR 1 / STOP N / PRE? / DATA?。 */
    private suspend fun deepFetch(): Boolean {
        session.command("WAV:SNAP")
        deepSeq = session.query("WAV:SEQ?", 3000L)?.toDoubleOrNull()?.toLong() ?: -1L
        if (deepSeq < 0) return false
        val rec = readRecordInfo() ?: return false
        val enabled = _settings.value?.channels?.mapIndexedNotNull { i, c -> if (c.enabled) i + 1 else null }
            .orEmpty()
        if (enabled.isEmpty()) return false
        val traces = ArrayList<Trace>(enabled.size)
        for (ch in enabled) {
            session.commands(listOf(
                "WAV:SOUR CHAN$ch", "WAV:STAR 1", "WAV:STOP ${rec.count}", "WAV:POIN 0"))
            val pre = session.query("WAV:PRE?", 4000L)?.let { Preamble.parse(it) } ?: continue
            val data = session.queryBlock("WAV:DATA?", 15000L) ?: continue
            val t = Parsers.parseRawSamples(data, pre)
            traces += Trace(ch, t.pre, t.min, t.max)
        }
        if (traces.isEmpty()) return false
        val f = Frame(deepSeq, traces, FrameKind.RECORD)
        _record.value = f
        _frame.value = f
        return true
    }

    private suspend fun fetchMeasurements() {
        val ch = _settings.value?.triggerSource ?: 1
        session.command("WAV:SOUR CHAN$ch")
        session.query("WAV:MEAS?", 2000L)?.let { Parsers.parseMeasurements(it)?.let { m -> _meas.value = m } }
    }

    private fun now() = System.currentTimeMillis()
}

// ---------------------------------------------------------------------- 万用表控制
//
// 完全采用 zoyi_gui/ui/dmmpanel.cpp 的命令与数据模型：
// SYST:DMM:RES? / STAT? / RANG:LIST? 读数，CONF:* / AUTO / RANG / FUNC2 设置。
// 只有并行会话（SYST:PAR ON）下，DMM 档位类命令才加 DMM: 前缀。

class MeterControl(private val session: ScpiSession, private val scope: CoroutineScope) {
    private val _reading = MutableStateFlow<MeterReading?>(null)
    private val _stats = MutableStateFlow<DmmStats?>(null)
    private val _ranges = MutableStateFlow<DmmRanges>(DmmRanges())
    private val _history = MutableStateFlow<List<Double>>(emptyList())
    private val _error = MutableStateFlow<String?>(null)
    private val _rel = MutableStateFlow<Double?>(null)
    private val _hold = MutableStateFlow(false)
    private val _ready = MutableStateFlow(false)

    val reading: StateFlow<MeterReading?> = _reading
    val stats: StateFlow<DmmStats?> = _stats
    val ranges: StateFlow<DmmRanges> = _ranges
    val history: StateFlow<List<Double>> = _history
    val error: StateFlow<String?> = _error
    val rel: StateFlow<Double?> = _rel
    val hold: StateFlow<Boolean> = _hold
    val ready: StateFlow<Boolean> = _ready

    private var job: Job? = null
    @Volatile private var prefixed = false
    private var lastFn = -1
    private var lastStatMs = 0L

    fun setPrefixed(on: Boolean) { prefixed = on }

    fun start(intervalMs: Long = 250) {
        if (job?.isActive == true) return
        job = scope.launch {
            try {
                _ready.value = true
                session.query("SYST:DMM:TEMP:UNIT?", 1500L)
                while (isActive) {
                    val line = session.query("SYST:DMM:RES?", 2500L)
                    if (!line.isNullOrEmpty()) {
                        Parsers.parseDmmResult(line)?.let { r ->
                            if (r.function?.index != lastFn) {
                                lastFn = r.function?.index ?: -1
                                refreshRanges(r.function)
                                _history.value = emptyList()
                            }
                            _reading.value = r
                            _hold.value = r.hold
                            val v = if (r.overload) null else r.value
                            if (v != null && !r.hold && _rel.value == null) {
                                _history.value = (_history.value + v).takeLast(600)
                            }
                        }
                    }
                    if (now() - lastStatMs > 1000) {
                        lastStatMs = now()
                        session.query("SYST:DMM:STAT?", 1500L)?.let {
                            Parsers.parseDmmStats(it)?.let { s -> _stats.value = s }
                        }
                    }
                    delay(intervalMs)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { _error.value = e.message }
            finally { _ready.value = false }
        }
    }

    private suspend fun refreshRanges(fn: MeterFunction?) {
        val line = session.query("SYST:DMM:RANG:LIST?", 2000L) ?: return
        _ranges.value = Parsers.parseDmmRanges(line, fn?.unit ?: "",
            noPrefix = fn == MeterFunction.TEMP)
    }

    fun stop() { job?.cancel(); job = null; lastFn = -1; _ready.value = false }

    /** DMM 档位命令：并行会话下加 DMM: 前缀；SYST:* 永不前缀（与 zoyi_gui 一致）。 */
    private fun prefixedDmm(cmd: String) = if (prefixed) "DMM:$cmd" else cmd

    private fun set(cmd: String, clearHistory: Boolean = false) {
        if (clearHistory) { _history.value = emptyList(); _rel.value = null }
        scope.launch {
            val errs = session.commandResult(cmd)
            _error.value = errs.firstOrNull()
            session.query("SYST:DMM:RES?", 2500L)?.let {
                Parsers.parseDmmResult(it)?.let { r -> _reading.value = r }
            }
        }
    }

    fun select(fn: MeterFunction) = set(prefixedDmm(fn.configure), clearHistory = true)
    fun autoRange() = set(prefixedDmm("AUTO 1"))
    fun manualRange(index: Int) = set(prefixedDmm("RANG $index"))
    fun setHold(on: Boolean) = set("SYST:DMM:HOLD ${if (on) 1 else 0}")
    fun setRelativeDevice(on: Boolean) = set("SYST:DMM:REL ${if (on) 1 else 0}")
    fun setSecondaryFrequency(on: Boolean) = set(prefixedDmm("FUNC2 ${if (on) "FREQ" else "NONE"}"))
    fun setTemperatureUnit(fahrenheit: Boolean) = set("SYST:DMM:TEMP:UNIT ${if (fahrenheit) "F" else "C"}")
    fun resetStatistics() = set("SYST:DMM:STAT:RES")

    /** 软件相对值（不写仪表，仅用于界面趋势）。 */
    fun setRelative() { _reading.value?.value?.let { _rel.value = it } }
    fun clearRelative() { _rel.value = null }
    fun toggleHold() {
        val next = !_hold.value
        _hold.value = next
        if (next) _history.value = emptyList()
        setHold(next)
    }
    fun clearError() { _error.value = null }

    private fun now() = System.currentTimeMillis()
}

// ---------------------------------------------------------------------- 信号源控制

class GeneratorControl(private val session: ScpiSession, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(GenState())
    private val _pinMode = MutableStateFlow(false)
    private val _voltsMode = MutableStateFlow<Boolean?>(false)
    private val _message = MutableStateFlow<String?>(null)
    val state: StateFlow<GenState> = _state
    /** 兼容旧界面：ZOYI 信号源为 DAC 电平码，不是电压幅度。 */
    val voltsMode: StateFlow<Boolean?> = _voltsMode
    val pinMode: StateFlow<Boolean> = _pinMode
    val message: StateFlow<String?> = _message

    // 硬件能力不变，PIN 检测只需一次；每次 refresh/set 都问一遍 SYST:CAP?
    // 会叠加串行查询耗时，是切换到信号源时明显卡顿的主因之一。
    @Volatile private var pinChecked = false
    @Volatile private var pinCache = false
    @Volatile private var refreshing = false

    private suspend fun detectPin(): Boolean {
        if (pinChecked) return pinCache
        val cap = session.query("SYST:CAP?", 1500L)
        val gen = cap?.let { Regex("(?:^|,)GEN=([A-Z]+)").find(it.uppercase())?.groupValues?.get(1) }
        val pin = gen == "PIN"
        pinCache = pin
        pinChecked = true
        _pinMode.value = pin
        return pin
    }

    /** 单条查询的短超时：信号源状态字段多，默认 2 s 串行叠加会卡住界面。 */
    private suspend fun q(cmd: String): String? = session.query(cmd, 900L)

    fun refresh() { scope.launch {
        if (refreshing) return@launch
        refreshing = true
        try {
            val pin = detectPin()
            val shape = GenShape.parse(q("SOUR:FUNC?")) ?: _state.value.shape
            val freq = Parsers.num(q("SOUR:FREQ?")) ?: _state.value.frequency
            val duty = Parsers.num(q("SOUR:PULS:DCYC?")) ?: _state.value.duty
            val out = Parsers.bool(q("OUTP?")) ?: false
            val prof = q("SOUR:LEV:PROF?")?.trim()?.trim('"')?.uppercase()?.take(3) ?: "DED"
            // PIN 型号无 DAC 电平（查询返回 -241），与 zoyi_gui 一致跳过这些字段。
            val low = if (pin) null else Parsers.num(q("SOUR:LEV:LOW?"))?.toInt()
            val high = if (pin) null else Parsers.num(q("SOUR:LEV:HIGH?"))?.toInt()
            val drive = if (pin) "FACT" else q("SOUR:SQU:DRIV?")?.trim()?.uppercase().orEmpty()
            val path = if (pin) "" else q("SOUR:LEV:PATH?")?.trim().orEmpty()
            val startup = q("OUTP:STAR?")?.trim()?.uppercase().orEmpty()
            _state.value = GenState(
                shape = shape, frequency = freq, duty = duty, output = out,
                level = if (prof in listOf("DED", "LOW", "HIGH", "CUST")) prof else "DED",
                lowCode = low, highCode = high,
                squareDrive = if (drive.startsWith("PWM")) "PWM" else "FACT",
                path = path, startup = if (startup.startsWith("REST")) "REST" else "OFF")
        } finally {
            refreshing = false
        }
    } }

    fun setShape(shape: GenShape) = set("SOUR:FUNC ${shape.scpi}") { copy(shape = shape) }
    fun setFrequency(hz: Double) = set("SOUR:FREQ ${Units.scpi(hz)}") { copy(frequency = hz) }
    fun setDuty(pct: Double) = set("SOUR:PULS:DCYC ${Units.scpi(pct)}") { copy(duty = pct) }
    fun setOutput(on: Boolean) = set("OUTP ${if (on) 1 else 0}") { copy(output = on) }
    fun setLevel(profile: String) = set("SOUR:LEV:PROF $profile") { copy(level = profile) }
    fun setLowCode(v: Int) = set("SOUR:LEV:LOW $v") { copy(lowCode = v) }
    fun setHighCode(v: Int) = set("SOUR:LEV:HIGH $v") { copy(highCode = v) }
    fun setSquareDrive(pwm: Boolean) = set("SOUR:SQU:DRIV ${if (pwm) "PWM" else "FACT"}") {
        copy(squareDrive = if (pwm) "PWM" else "FACT")
    }
    fun setStartup(restore: Boolean) = set("OUTP:STAR ${if (restore) "REST" else "OFF"}") {
        copy(startup = if (restore) "REST" else "OFF")
    }

    private fun set(cmd: String, change: GenState.() -> GenState) {
        // 乐观更新：界面立即响应。旧实现每次 set 都全量 refresh 11 个字段，
        // 每次调整频率/波形都要串行等一圈查询，操作明显发卡。
        _state.value = _state.value.change()
        _message.value = null
        scope.launch {
            val errs = session.commandResult(cmd)
            if (errs.isNotEmpty()) {
                _message.value = "$cmd：${errs.first()}（仪表保留了原设置）"
                refresh() // 被仪表拒绝时回读真实状态，纠正乐观值
            }
        }
    }

    fun clearMessage() { _message.value = null }
}

// ---------------------------------------------------------------------- 仪表屏幕控制
//
// 严格按 bve/OpenOSC 固件的 settings 路径实现（src/scpi/settings.cpp +
// src/settings/setting_paths.cpp，docs/SCPI_DESKTOP.md「Settings paths」）：
//   SYST:SET? "display.brightness"        读取当前背光亮度（JSON 数字 0..100）
//   SYST:SET "display.brightness",<n>     设置背光亮度；0 即熄灭屏幕输出
// 亮度是仪表持久设置。连接时先读取并记住原亮度，再置 0 熄屏；断开前写回原亮度。
// 固件没有"USB 断开自动恢复亮度"的逻辑（power_policy.cpp 只读亮度、不写），
// 物理拔线瞬间链路已断无法写回，此限制已在界面如实说明。

class ScreenControl(private val session: ScpiSession, private val scope: CoroutineScope) {
    private val _autoBlank = MutableStateFlow(true)    // 连接后自动熄屏开关
    private val _blanked = MutableStateFlow(false)     // 当前屏幕是否已熄灭
    private val _original = MutableStateFlow<Int?>(null) // 熄屏前的原亮度
    private val _supported = MutableStateFlow(true)    // 仪表是否支持该设置项
    private val _message = MutableStateFlow<String?>(null)

    val autoBlank: StateFlow<Boolean> = _autoBlank
    val blanked: StateFlow<Boolean> = _blanked
    val original: StateFlow<Int?> = _original
    val supported: StateFlow<Boolean> = _supported
    val message: StateFlow<String?> = _message

    private val path = "\"display.brightness\""

    private suspend fun readBrightness(): Int? {
        val line = session.query("SYST:SET? $path", 1500L) ?: return null
        val v = line.trim().trim('"').toIntOrNull() ?: return null
        return v.coerceIn(0, 100)
    }

    /** 固件原生命令：SYST:SET "display.brightness",<n>（0 熄灭）。 */
    private suspend fun applyBlank(blank: Boolean): Boolean {
        val target = if (blank) 0 else (_original.value ?: 65)
        val errs = session.commandResult("SYST:SET $path,$target")
        return errs.isEmpty()
    }

    /** 连接成功后调用：记住原亮度并按设置熄屏。 */
    suspend fun onConnected() {
        _message.value = null
        val current = readBrightness()
        if (current == null) {
            _supported.value = false
            _message.value = "仪表不支持背光亮度设置，已跳过熄屏功能"
            return
        }
        _supported.value = true
        _original.value = current
        if (!_autoBlank.value) {
            _blanked.value = current == 0
            return
        }
        if (applyBlank(true)) {
            _blanked.value = true
            _message.value = "连接成功，仪表屏幕已自动熄灭（原亮度 $current%）"
        } else {
            _message.value = "自动熄屏失败，仪表拒绝了亮度设置"
        }
    }

    /** 断开前调用：把原亮度写回仪表（仅 App 内主动断开有效）。 */
    suspend fun onDisconnect() {
        val originalValue = _original.value ?: return
        if (!_blanked.value) return
        val errs = session.commandResult("SYST:SET $path,$originalValue")
        if (errs.isEmpty()) {
            _blanked.value = false
            _message.value = "已恢复仪表屏幕亮度：$originalValue%"
        } else {
            _message.value = "恢复亮度失败：${errs.first()}"
        }
    }

    /** 手动点亮 / 熄灭：异步执行，界面先响应。 */
    fun setBlank(blank: Boolean) {
        _blanked.value = blank
        _message.value = null
        scope.launch {
            val ok = applyBlank(blank)
            if (!ok) {
                _blanked.value = !blank
                _message.value = "屏幕控制失败，仪表拒绝了亮度设置"
            } else {
                _message.value = if (blank) "仪表屏幕已熄灭" else "仪表屏幕已点亮"
            }
        }
    }

    fun setAutoBlank(on: Boolean) { _autoBlank.value = on }
    fun clearMessage() { _message.value = null }
}

