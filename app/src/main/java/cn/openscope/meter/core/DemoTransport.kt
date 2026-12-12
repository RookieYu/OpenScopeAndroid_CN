package cn.openscope.meter.core

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import java.util.Random

/**
 * 模拟一台 ZT703S，讲同样的 SCPI 子集，让 App 在没有硬件时也能完整体验。
 * CH1 = 1 kHz 正弦（带少量谐波与噪声），CH2 = 5 kHz 脉冲串。
 */
class DemoTransport : Transport {
    override val description = "演示模式（模拟仪表）"

    private val out = Channel<ByteArray>(Channel.UNLIMITED)
    private var pending: ByteArray? = null
    private var pendingAt = 0
    private val lineBuf = StringBuilder()
    @Volatile private var closed = false

    // 示波器状态
    private var timeScale = 500e-6
    private var triggerPos = 50.0
    private var trigSource = 1
    private var trigRising = true
    private var trigLevel = 0.0
    private var noiseReject = false
    private var trigMode = "EDGE"
    private var sweep = "AUTO"
    private var running = true
    private var singleArmed = false
    private var rollAllowed = true
    private var memDepth = 16384
    private val chOn = booleanArrayOf(true, true)
    private val chAc = booleanArrayOf(false, false)
    private val chProbe = doubleArrayOf(1.0, 1.0)
    private val chScale = doubleArrayOf(0.5, 1.0)
    private val chOffset = doubleArrayOf(0.0, -1.5)
    private var wavSource = 1
    private var wavStart = 1
    private var wavStop = 16384
    private var wavPoints = 0
    private var peakMode = false
    private var seq = 0L
    private var ese = 0
    private val errors = ArrayDeque<String>()
    private var held: Array<FloatArray>? = null
    private var parallel = false

    // 万用表 / 信号源状态（dmmFn 与 MeterFunction.index 一致）
    private var dmmFn = 0
    private var dmmRange = 1
    private var dmmAuto = true
    private var dmmHold = false
    private var dmmRel = false
    private var tempUnit = "C"
    private var secondaryOn = false
    private var dmmSeq = 0L
    private var meterMode = "SCOP"
    private var genShape = "SIN"
    private var genFreq = 1000.0
    private var genAmp = 3.3
    private var genDuty = 50.0
    private var genOn = false
    private var levelProfile = "DED"
    private var tcType = "K"
    private var arbCodes = IntArray(0)

    private val random = Random(1234)
    private val signalFrequency1 = 1000.0
    private val signalFrequency2 = 5000.0

    // ------------------------------------------------------------------ Transport

    override suspend fun write(data: ByteArray) {
        if (closed) return
        var start = 0
        for (i in data.indices) {
            if (data[i] == '\n'.code.toByte()) {
                if (i > start) {
                    val line = String(data, start, i - start, Charsets.ISO_8859_1).trim()
                    if (line.isNotEmpty()) handleLine(line)
                }
                start = i + 1
            }
        }
    }

    override suspend fun read(buffer: ByteArray): Int {
        pending?.let { p ->
            val n = minOf(buffer.size, p.size - pendingAt)
            System.arraycopy(p, pendingAt, buffer, 0, n)
            pendingAt += n
            if (pendingAt >= p.size) pending = null
            return n
        }
        val next = withTimeoutOrNull(200) { out.receive() } ?: return 0
        pending = next
        pendingAt = 0
        val n = minOf(buffer.size, next.size)
        System.arraycopy(next, 0, buffer, 0, n)
        pendingAt = n
        if (pendingAt >= next.size) pending = null
        return n
    }

    override fun close() { closed = true }

    // ------------------------------------------------------------------ 应答 helper

    private fun reply(text: String) { out.trySend((text + "\n").toByteArray(Charsets.ISO_8859_1)) }

    private fun replyBlock(body: ByteArray) {
        // IEEE 488.2 定长块：#<长度位数><长度>，统一用 9 位定宽，与仪表固件一致
        val len = body.size.toString().padStart(9, '0')
        val head = "#9$len".toByteArray(Charsets.ISO_8859_1)
        val msg = ByteArray(head.size + body.size + 1)
        System.arraycopy(head, 0, msg, 0, head.size)
        System.arraycopy(body, 0, msg, head.size, body.size)
        msg[msg.size - 1] = '\n'.code.toByte()
        out.trySend(msg)
    }

    private fun error(code: Int, msg: String) { errors.addLast("$code,\"$msg\"") }

    private fun num(v: Double) = String.format(Locale.ROOT, "%.6g", v)

    // ------------------------------------------------------------------ 命令处理

    private fun handleLine(raw: String) {
        val sp = raw.indexOf(' ')
        val header = (if (sp < 0) raw else raw.substring(0, sp)).uppercase().removePrefix(":")
        val arg = if (sp < 0) "" else raw.substring(sp + 1).trim()
        val query = header.endsWith("?")
        val h = header.removeSuffix("?")

        fun dArg(): Double? {
            val a = arg.trim().uppercase()
            val mult = when {
                a.endsWith("MV") -> 1e-3; a.endsWith("US") -> 1e-6; a.endsWith("NS") -> 1e-9
                a.endsWith("MS") -> 1e-3; else -> 1.0
            }
            return a.trimEnd('V', 'S', 'U', 'N', 'M').toDoubleOrNull()?.times(mult)
        }
        fun bArg(): Boolean? = when (arg.uppercase()) { "1", "ON" -> true; "0", "OFF" -> false; else -> null }

        // 万用表档位：并行会话下为 DMM:CONF:*，DMM profile 下为 CONF:*
        val confArg = h.removePrefix("DMM:").let { if (it.startsWith("CONF")) it.removePrefix("CONF").removePrefix(":") else null }
        if (confArg != null) {
            handleDmmConfig(confArg.replace("?", ""), query)
            return
        }

        val chMatch = Regex("^CHAN(\\d)(:.*)$").find(h)
        if (chMatch != null) {
            val ch = chMatch.groupValues[1].toInt()
            if (ch !in 1..2) { error(-114, "通道号越界"); if (query) reply("NAN"); return }
            val sub = chMatch.groupValues[2].removePrefix(":")
            val i = ch - 1
            when (sub) {
                "DISP" -> if (query) reply(if (chOn[i]) "1" else "0") else chOn[i] = bArg() ?: chOn[i]
                "COUP" -> if (query) reply(if (chAc[i]) "AC" else "DC") else chAc[i] = arg.uppercase().startsWith("AC")
                "PROB" -> if (query) reply(num(chProbe[i])) else dArg()?.let { chProbe[i] = it }
                "SCAL" -> if (query) reply(num(chScale[i])) else dArg()?.let { chScale[i] = it }
                "OFFS" -> if (query) reply(num(chOffset[i])) else dArg()?.let { chOffset[i] = it }
                "FCNT" -> reply(num(if (ch == 1) signalFrequency1 else signalFrequency2))
                else -> if (query) reply("NAN")
            }
            return
        }

        when (h) {
            "*IDN" -> reply("OpenOSC,ZT703S (演示),DEMO0001,demo")
            "*CLS" -> errors.clear()
            "*RST" -> Unit
            "*OPC" -> if (query) reply("1")
            "*ESE" -> if (query) reply(ese.toString()) else ese = arg.toIntOrNull() ?: 0
            "SYST:ERR" -> reply(errors.removeFirstOrNull() ?: "0,\"No error\"")
            "SYST:CAP" -> reply("MODEL=ZT703S,FW=demo,CHAN=2,REC=$memDepth,GEN=DAC,DMM=6000,PAR=1,DATA=WAVE;ENV;VIEW;MEAS")
            "SYST:PAR" -> if (query) reply(if (parallel) "1" else "0") else parallel = bArg() ?: parallel
            "SYST:REM" -> if (query) reply("0") else Unit
            "SYST:MODE" -> if (query) reply(meterMode) else if (arg.isNotEmpty()) meterMode = arg.uppercase().take(3)
            "SYST:DMM:RES" -> reply(dmmResult())
            "SYST:DMM:STAT" -> reply("0,NAN,NAN,NAN,0,$dmmSeq")
            "SYST:DMM:STAT:RES" -> Unit
            "SYST:DMM:RANG:LIST" -> reply(listOf("4", "1000", "100", "10", "1").joinToString(","))
            "SYST:DMM:HOLD" -> if (query) reply(if (dmmHold) "1" else "0") else dmmHold = bArg() ?: dmmHold
            "SYST:DMM:REL" -> if (query) reply(if (dmmRel) "1" else "0") else dmmRel = bArg() ?: dmmRel
            "SYST:DMM:TEMP:UNIT" -> if (query) reply(tempUnit) else if (arg.isNotEmpty()) tempUnit = arg.uppercase().take(1)
            "SYST:DMM:TEMP:TYPE" -> if (query) reply(tcType) else if (arg.length == 1) tcType = arg.uppercase()

            "RUN" -> { running = true; singleArmed = false; if (sweep == "SING") sweep = "AUTO" }
            "STOP" -> running = false
            "SING" -> { running = true; singleArmed = true }
            "TFOR", "TRIG:FORC" -> seq++
            "AUTO" -> if (arg.isNotEmpty()) {
                // DMM profile 的 AUTO 1/0：自动量程
                dmmAuto = bArg() ?: true
                if (dmmAuto) dmmRange = 1
            } else autoSetupDemo()
            "AUT" -> autoSetupDemo()
            "TIM:SCAL" -> if (query) reply(num(timeScale)) else dArg()?.let {
                if (it >= 1e-8 && it <= 20) timeScale = it else error(-222, "数据超出范围") }
            "TIM:OFFS" -> if (query) reply(num((0.5 - triggerPos / 100.0) * 10 * timeScale)) else dArg()?.let {
                triggerPos = (50.0 - it / (10 * timeScale) * 100.0).coerceIn(0.0, 100.0) }
            "TRIG:POS" -> if (query) reply(num(triggerPos)) else dArg()?.let { triggerPos = it.coerceIn(0.0, 100.0) }
            "TRIG:STAT" -> reply(triggerState())
            "TRIG:SWE", "TRIG:EDGE:SWE" -> if (query) reply(sweep) else sweep = when (arg.uppercase().take(4)) {
                "NORM" -> "NORM"; "SING" -> "SING"; else -> "AUTO" }
            "TRIG:EDGE:SOUR" -> if (query) reply("CHAN$trigSource") else arg.uppercase().removePrefix("CHAN").toIntOrNull()?.let {
                if (it in 1..2 && chOn[it - 1]) trigSource = it else error(-221, "设置冲突") }
            "TRIG:EDGE:SLOP" -> if (query) reply(if (trigRising) "POS" else "NEG") else trigRising = !arg.uppercase().startsWith("NEG")
            "TRIG:EDGE:LEV" -> if (query) reply(num(trigLevel)) else dArg()?.let { trigLevel = it }
            "TRIG:EDGE:NREJ" -> if (query) reply(if (noiseReject) "1" else "0") else noiseReject = bArg() ?: noiseReject
            "TRIG:MODE" -> if (query) reply(trigMode) else arg.uppercase().take(4).let { m ->
                when (m) { "EDGE", "PULS", "RUNT", "SLOP" -> trigMode = m; "VID", "VIDE" -> trigMode = "VID"
                    else -> error(-224, "非法的参数值") } }
            "TRIG:POL" -> if (query) reply(if (trigRising) "POS" else "NEG") else trigRising = !arg.uppercase().startsWith("NEG")
            "ACQ:MDEP" -> if (query) reply(memDepth.toString()) else dArg()?.let { memDepth = it.toInt().coerceIn(1024, 65536) }
            "ACQ:ROLL" -> if (query) reply(if (rollAllowed) "1" else "0") else rollAllowed = bArg() ?: rollAllowed
            "ACQ:INT" -> if (query) reply("0")
            "ACQ:INT:STAT" -> reply("0,0")
            "ACQ:PROG" -> reply("0,$seq,0,0")
            "ACQ:SRAT" -> reply(num(1.0 / sampleInterval()))
            "ACQ:FRAM" -> reply(seq.toString())
            "MEAS:FCNT" -> reply(num(if (trigSource == 1) signalFrequency1 else signalFrequency2))
            "MEAS:FCNT:QUAL" -> reply("CLEAN,0")
            "ACQ:SETT" -> reply((
                listOf(num(timeScale), num((0.5 - triggerPos / 100.0) * 10 * timeScale), "CHAN$trigSource",
                    if (trigRising) "POS" else "NEG", num(trigLevel), if (noiseReject) "1" else "0", num(triggerPos),
                    memDepth.toString(), if (rollAllowed) "1" else "0", "0")
                    + channelFields(1) + channelFields(2)
                    + listOf(trigMode, "ANY", "1e-6", "1e-3", "0.5", "2.5")
                ).joinToString("|"))
            "ACQ:STAT" -> reply(listOf(triggerState(), sweep, num(1.0 / sampleInterval()), "0,0",
                "0,$seq,0,0", num(signalFrequency1), num(signalFrequency2), "CLEAN,0", "0").joinToString("|"))

            "WAV:MODE", "WAV:FORM" -> Unit
            "WAV:SOUR" -> if (query) reply("CHAN$wavSource") else arg.uppercase().removePrefix("CHAN").toIntOrNull()?.let { wavSource = it }
            "WAV:STAR" -> if (query) reply(wavStart.toString()) else arg.toIntOrNull()?.let { wavStart = it }
            "WAV:STOP" -> if (query) reply(wavStop.toString()) else arg.toIntOrNull()?.let { wavStop = it }
            "WAV:POIN" -> if (query) reply(wavPoints.toString()) else arg.toIntOrNull()?.let { wavPoints = maxOf(0, it) }
            "WAV:POIN:MODE" -> if (query) reply(if (peakMode) "PEAK" else "STR") else peakMode = arg.uppercase().startsWith("PEAK")
            "WAV:SNAP" -> Unit
            "WAV:SEQ" -> reply(seq.toString())
            "WAV:PRE" -> reply(preamble(wavSource, if (wavPoints == 0) 0 else bppCount(), effectiveCount(),
                sampleInterval() * (if (wavPoints == 0) 1 else stride()), recordStart()))
            "WAV:FRAM", "WAV:VIEW", "WAV:ENV" -> replyBlock(frameBlock())
            "WAV:DATA" -> replyBlock(rawBlock())
            "WAV:MEAS" -> reply(measurements())

            // 万用表（DMM: 前缀由 handleLine 开头剥离）
            "DMM:FUNC" -> reply("\"${functionName(dmmFn)}\"")
            "DMM:MEAS" -> reply(num(dmmValue()))
            "DMM:AUTO" -> { dmmAuto = true; dmmRange = 1 }
            "DMM:RANG" -> { dmmAuto = false; arg.toIntOrNull()?.let { dmmRange = it } }
            "RANG" -> if (query) reply(dmmRange.toString()) else {
                dmmAuto = false; arg.toIntOrNull()?.let { dmmRange = it }
            }
            "FUNC2" -> if (query) reply(if (secondaryOn) "FREQ" else "NONE") else secondaryOn = arg.uppercase().startsWith("FREQ")

            // 信号源
            "SOUR:FUNC" -> if (query) reply(genShape) else genShape = arg.uppercase().take(4).let {
                if (it == "HALF") "HALF" else it.take(3) }
            "SOUR:FREQ" -> if (query) reply(num(genFreq)) else dArg()?.let { genFreq = it }
            "SOUR:VOLT" -> if (query) reply(num(genAmp)) else dArg()?.let { genAmp = it }
            "SOUR:PULS:DCYC" -> if (query) reply(num(genDuty)) else dArg()?.let { genDuty = it }
            "OUTP" -> if (query) reply(if (genOn) "1" else "0") else genOn = bArg() ?: genOn
            "SOUR:LEV:PROF" -> if (query) reply(levelProfile) else levelProfile = arg.uppercase().take(4)
            "SOUR:LEV:LOW" -> if (query) reply("0") else Unit
            "SOUR:LEV:HIGH" -> if (query) reply("4095") else Unit
            "SOUR:LEV:PATH" -> reply("DAC")
            "SOUR:SQU:DRIV" -> if (query) reply("FACT") else Unit
            "OUTP:STAR" -> if (query) reply("OFF") else Unit
            "SOUR:ARB:DATA" -> Unit
            else -> if (query) reply("NAN")
        }
    }

    private fun handleDmmConfig(arg: String, query: Boolean) {
        if (query) { reply("\"${functionName(dmmFn)}\""); return }
        dmmFn = when {
            arg.startsWith("VOLT:AC", true) || arg.startsWith("MVOL:AC", true) -> 1
            arg.startsWith("VOLT", true) || arg.startsWith("MVOL", true) -> 0
            arg.startsWith("RES", true) -> 2
            arg.startsWith("CONT", true) -> 3
            arg.startsWith("DIOD", true) -> 4
            arg.startsWith("CAP", true) -> 5
            arg.startsWith("CURR:AC", true) || arg.startsWith("MCUR:AC", true) -> 7
            arg.startsWith("CURR", true) || arg.startsWith("MCUR", true) -> 6
            arg.startsWith("TEMP", true) -> 12
            else -> dmmFn
        }
        if (arg.startsWith("MVOL", true)) dmmFn = if (arg.contains("AC", true)) 9 else 8
        if (arg.startsWith("MCUR", true)) dmmFn = if (arg.contains("AC", true)) 11 else 10
        dmmSeq++
    }

    private fun functionName(i: Int) = when (i) {
        0 -> "VOLT"; 1 -> "VOLT AC"; 2 -> "RES"; 3 -> "CONT"; 4 -> "DIOD"
        5 -> "CAP"; 6 -> "CURR"; 7 -> "CURR AC"; 8 -> "VOLT"; 9 -> "VOLT AC"
        10 -> "CURR"; 11 -> "CURR AC"; 12 -> "TEMP"; else -> "VOLT"
    }

    private fun dmmResult(): String {
        dmmSeq++
        val v = dmmValue()
        val secondary = if (secondaryOn && !dmmHold) num(120.5) else "NAN"
        return listOf(dmmFn.toString(), num(v), "0", secondary,
            if (secondaryOn) "5" else "0", dmmRange.toString(),
            if (dmmAuto) "1" else "0", if (dmmHold) "1" else "0",
            if (dmmRel) "1" else "0", dmmSeq.toString(), "0").joinToString(",")
    }

    /** WAV:DATA? 返回当前窗口的原始字节（整段记录，POIN 0）。 */
    private fun rawBlock(): ByteArray {
        val n = if (wavPoints == 0) memDepth else effectiveCount()
        val count = minOf(n, 65536)
        val bos = ByteArrayOutputStream()
        val dt = sampleInterval() * (if (wavPoints == 0) 1 else stride())
        val t0 = if (wavPoints == 0) recordStart() else recordStart() + (wavStart - 1) * sampleInterval()
        val yi = yinc(wavSource)
        val yo = (chOffset[wavSource - 1] / yi + 128.0).toInt().coerceIn(0, 255)
        for (i in 0 until count) {
            val t = t0 + i * dt
            val v = 1.6 * sin(2 * PI * signalFrequency1 * t)
            bos.write((v / yi + yo).toInt().coerceIn(0, 255))
        }
        return bos.toByteArray()
    }

    private fun autoSetupDemo() {
        timeScale = 500e-6
        if (demoPartActive()) {
            timeScale = 100e-6
            chOffset[0] = -1.65; chOffset[1] = -1.65; trigLevel = 1.65
        } else {
            chScale[0] = 0.5; chScale[1] = 1.0
            chOffset[0] = 0.0; chOffset[1] = -1.5; trigLevel = 0.0
        }
        triggerPos = 50.0; trigSource = 1
    }

    private fun demoPartActive() = false

    private fun triggerState() = when {
        !running -> "STOP"
        rollAllowed && timeScale >= 0.2 && sweep == "AUTO" -> "RUN"
        sweep == "AUTO" -> "AUTO"
        else -> "TD"
    }

    private fun sampleInterval(): Double {
        // 每格约 273 点，10 格一屏
        return (10.0 * timeScale) / 2730.0
    }

    private fun recordStart(): Double {
        val pos = triggerPos
        return if (pos <= 0.0) 0.0 else -(pos / 100.0) * memDepth * sampleInterval()
    }

    private fun stride(): Int {
        if (wavPoints == 0) return 1
        val count = wavStop - wavStart + 1
        return maxOf(1, ceil(count.toDouble() / wavPoints).toInt())
    }

    private fun effectiveCount(): Int {
        if (wavPoints == 0) return memDepth
        val count = wavStop - wavStart + 1
        return ceil(count.toDouble() / stride()).toInt().coerceAtLeast(1)
    }

    private fun bppCount() = if (peakMode && stride() > 1) 1 else 0

    private fun channelFields(ch: Int): List<String> = listOf(
        if (chOn[ch - 1]) "1" else "0",
        if (chAc[ch - 1]) "AC" else "DC",
        num(chProbe[ch - 1]), num(chScale[ch - 1]), num(chOffset[ch - 1]))

    /** 每码值电压：每格 80/3 个码值。yorg = 偏移/yi，yref = 128（零伏在码值 128）。 */
    private fun yinc(ch: Int) = chScale[ch - 1] * 3.0 / 80.0

    private fun code(ch: Int, v: Float): Int {
        val yi = yinc(ch)
        val yorg = chOffset[ch - 1] / yi
        return (v / yi + yorg + 128.0).roundToInt().coerceIn(0, 255)
    }

    private fun preamble(ch: Int, type: Int, points: Int, dt: Double, t0: Double): String {
        val yi = yinc(ch)
        return listOf(0, type, points, points, num(dt), num(t0), "0",
            num(yi), num(chOffset[ch - 1] / yi), "128").joinToString(",")
    }

    private fun frameBlock(): ByteArray {
        val n = effectiveCount()
        val dt = sampleInterval() * stride()
        val t0 = recordStart() + (wavStart - 1) * sampleInterval()
        val bpp = bppCount()
        val nch = 2
        val bos = ByteArrayOutputStream()
        bos.write("$seq,$nch\n".toByteArray(Charsets.ISO_8859_1))
        for (ch in 1..2) {
            bos.write("CHAN$ch,${preamble(ch, bpp, n, dt, t0)}\n".toByteArray(Charsets.ISO_8859_1))
        }
        // 同步生成两个通道，保证是同一次“采集”
        val c1 = FloatArray(n)
        val c2 = FloatArray(n)
        val f1 = if (genOn && genShape == "SQU") genFreq else signalFrequency1
        for (i in 0 until n) {
            val t = t0 + i * dt
            c1[i] = (1.6 * sin(2 * PI * f1 * t) + 0.06 * sin(2 * PI * 3 * f1 * t) + 0.02 * random.nextGaussian()).toFloat()
            val ph = (t * signalFrequency2) - floor(t * signalFrequency2)
            c2[i] = ((if (ph < 0.5) 2.6 else 0.0) + 0.015 * random.nextGaussian()).toFloat()
        }
        for (ch in 1..2) {
            val data = if (ch == 1) c1 else c2
            for (v in data) {
                bos.write(code(ch, v))
                if (bpp == 1) bos.write(code(ch, v + 0.12f))
            }
        }
        if (singleArmed) { running = false; singleArmed = false }
        return bos.toByteArray()
    }

    private fun measurements(): String {
        // freq, vpp, rms, period, mean, min, max, acRms, duty, rising, ?, counter, amplitude, top, bottom
        return listOf(num(1000.0), num(3.2), num(1.13), num(1e-3), num(0.0), num(-1.6), num(1.6),
            num(1.13), num(50.0), num(1000.0), "0", num(1000.0), num(3.2), num(1.6), num(-1.6), "0", "NONE").joinToString(",")
    }

    private fun dmmValue(): Double = when (dmmFn) {
        0, 1, 8, 9 -> 3.298 + 0.0005 * random.nextGaussian()
        6, 7, 10, 11 -> 0.01234 + 1e-5 * random.nextGaussian()
        2 -> 101.7 + 0.02 * random.nextGaussian()
        3 -> 0.4 + 0.01 * random.nextGaussian()
        4 -> 0.621 + 0.0005 * random.nextGaussian()
        5 -> 1.02e-6 + 1e-9 * random.nextGaussian()
        12 -> 25.3 + 0.05 * random.nextGaussian()
        else -> 1.0
    }
}
