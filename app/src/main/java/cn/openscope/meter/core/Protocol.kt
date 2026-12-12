package cn.openscope.meter.core

import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10

// ------------------------------------------------------------------ 数据模型

/** WAV:PRE? 的通道定标: format,type,points,count,xinc,xorig,xref,yinc,yorig,yref。
 *  电压 = (码值 - yorg - yref) * yinc；时间 = xorig + i*xinc（相对触发点）。 */
data class Preamble(
    val format: Int, val type: Int, val points: Int, val count: Int,
    val xinc: Double, val xorig: Double, val xref: Double,
    val yinc: Double, val yorg: Double, val yref: Double,
) {
    val isPeak: Boolean get() = type == 1
    val voltsPerDiv: Double get() = yinc * CODES_PER_DIV
    fun volts(code: Int): Float = ((code - yorg - yref) * yinc).toFloat()

    companion object {
        const val CODES_PER_DIV = 80.0 / 3.0   // 示波器每格 80/3 个码值
        fun parse(line: String): Preamble? = parse(line.trim().split(','))
        fun parse(f: List<String>, from: Int = 0): Preamble? {
            if (f.size < from + 10) return null
            fun d(i: Int) = f[from + i].trim().toDoubleOrNull()
            fun n(i: Int) = d(i)?.toInt()
            val p = Preamble(
                n(0) ?: return null, n(1) ?: return null, n(2) ?: return null, n(3) ?: return null,
                d(4) ?: return null, d(5) ?: return null, d(6) ?: return null,
                d(7) ?: return null, d(8) ?: return null, d(9) ?: return null)
            return if (p.points > 0 && p.xinc > 0.0 && p.yinc > 0.0) p else null
        }
    }
}

/** 一个通道的波形（已换算为伏特）；峰值模式下 max 不为 null。 */
class Trace(
    val channel: Int, val pre: Preamble,
    val min: FloatArray, val max: FloatArray? = null,
) {
    val count: Int get() = min.size
    val isPeak: Boolean get() = max != null
    val dt: Double get() = pre.xinc
    val t0: Double get() = pre.xorig
    fun timeAt(i: Int): Double = pre.xorig + i * pre.xinc
}

enum class FrameKind { WAVE, VIEW, RECORD }

/** 一次采集（同一次触发的双通道数据）。 */
class Frame(val seq: Long, val traces: List<Trace>, val kind: FrameKind = FrameKind.WAVE) {
    fun trace(ch: Int): Trace? = traces.firstOrNull { it.channel == ch }
}

data class ChannelSettings(
    val enabled: Boolean = true,
    val acCoupled: Boolean = false,
    val probe: Double = 1.0,
    val scale: Double = 1.0,      // 伏/格
    val offset: Double = 0.0,     // 伏
)

data class ScopeSettings(
    val timeScale: Double = 500e-6,        // 秒/格
    val timeOffset: Double = 0.0,
    val triggerSource: Int = 1,
    val triggerRising: Boolean = true,
    val triggerLevel: Double? = 0.0,
    val noiseReject: Boolean = false,
    val triggerPosition: Double = 50.0,    // 百分比，0 = 屏幕左缘
    val memoryDepth: Int? = null,
    val channels: List<ChannelSettings> = listOf(ChannelSettings(), ChannelSettings(offset = -2.0)),
    val triggerMode: String = "EDGE",
) {
    fun channel(ch: Int): ChannelSettings = channels.getOrNull(ch - 1) ?: ChannelSettings()
}

data class ScopeStatus(
    val triggerState: String = "AUTO",
    val sampleRate: Double? = null,
) {
    val stopped: Boolean get() = triggerState == "STOP" || triggerState == "HALT"
}

data class DeviceInfo(
    val idn: String = "", val model: String = "", val firmware: String = "",
    val channels: Int = 2, val maxRecord: Int? = null, val caps: String = "",
)

/** 固件自带的测量结果（WAV:MEAS?）。 */
data class Measurements(
    val frequency: Double? = null, val period: Double? = null,
    val vpp: Double? = null, val rms: Double? = null, val mean: Double? = null,
    val min: Double? = null, val max: Double? = null, val acRms: Double? = null,
    val duty: Double? = null, val amplitude: Double? = null,
    val top: Double? = null, val bottom: Double? = null,
)

// ------------------------------------------------------------------ 万用表

enum class MeterFunction(val label: String, val unit: String, val configure: String) {
    VDC("直流电压", "V", "DMM:CONF:VOLT:DC"),
    VAC("交流电压", "V", "DMM:CONF:VOLT:AC"),
    ADC("直流电流", "A", "DMM:CONF:CURR:DC"),
    AAC("交流电流", "A", "DMM:CONF:CURR:AC"),
    OHM("电阻", "Ω", "DMM:CONF:RES"),
    CONT("通断", "Ω", "DMM:CONF:CONT"),
    DIODE("二极管", "V", "DMM:CONF:DIOD"),
    CAP("电容", "F", "DMM:CONF:CAP"),
    TEMP("温度", "°C", "DMM:CONF:TEMP"),
}

data class MeterReading(
    val function: MeterFunction? = null,
    val value: Double? = null,
    val overload: Boolean = false,
    val rawFunction: String = "",
)

// ------------------------------------------------------------------ 信号源

enum class GenShape(val scpi: String, val label: String) {
    SINE("SIN", "正弦波"), SQUARE("SQU", "方波"), TRIANGLE("TRI", "三角波"),
    RAMP("RAMP", "斜坡波"), PULSE("POS", "脉冲波"), ARB("ARB", "任意波");

    companion object {
        fun parse(s: String?): GenShape? = entries.firstOrNull { it.scpi == s?.trim()?.uppercase() }
    }
}

data class GenState(
    val shape: GenShape = GenShape.SINE,
    val frequency: Double = 1000.0,
    val amplitude: Double? = null,
    val duty: Double? = null,
    val output: Boolean = false,
    val level: String? = null,   // ZT703S 电平预设: DED/LOW/HIGH/CUST
)

// ------------------------------------------------------------------ 解析器

object Parsers {
    fun num(s: String?): Double? {
        val t = s?.trim()?.trim('"') ?: return null
        if (t.isEmpty() || t.equals("NAN", ignoreCase = true)) return null
        val v = t.toDoubleOrNull() ?: return null
        return if (v.isNaN() || v.isInfinite() || v >= 9.8e37) null else v
    }

    fun bool(s: String?): Boolean? = when (s?.trim()?.uppercase()) {
        "1", "ON" -> true
        "0", "OFF" -> false
        else -> null
    }

    /** 解析 WAV:FRAM? / WAV:ENV? 负载: seq,nch LF，每通道 CHANn,<preamble> LF，随后是各通道数据。 */
    fun parseFrameBlock(data: ByteArray, kind: FrameKind = FrameKind.WAVE): Frame? {
        var pos = indexOf(data, '\n'.code.toByte(), 0)
        if (pos < 0) return null
        val head = String(data, 0, pos, Charsets.ISO_8859_1).trim().split(',')
        if (head.size < 2) return null
        val seq = head[0].trim().toLongOrNull() ?: return null
        val nch = head[1].trim().toIntOrNull() ?: return null
        if (nch !in 1..4) return null
        pos++
        val headers = ArrayList<Pair<Int, Preamble>>(nch)
        repeat(nch) {
            val nl = indexOf(data, '\n'.code.toByte(), pos)
            if (nl < 0) return null
            val f = String(data, pos, nl - pos, Charsets.ISO_8859_1).trim().split(',')
            pos = nl + 1
            if (f.isEmpty() || !f[0].startsWith("CHAN")) return null
            val ch = f[0].substring(4).toIntOrNull() ?: return null
            val pre = Preamble.parse(f, 1) ?: return null
            headers += ch to pre
        }
        val traces = ArrayList<Trace>(nch)
        for ((ch, pre) in headers) {
            val bpp = if (pre.isPeak) 2 else 1
            val need = pre.points * bpp
            if (pos + need > data.size) return null
            val yo = (pre.yorg + pre.yref).toFloat()
            val yi = pre.yinc.toFloat()
            val n = pre.points
            val min = FloatArray(n)
            var max: FloatArray? = null
            if (bpp == 2) {
                val mx = FloatArray(n)
                for (i in 0 until n) {
                    min[i] = ((data[pos + 2 * i].toInt() and 0xFF) - yo) * yi
                    mx[i] = ((data[pos + 2 * i + 1].toInt() and 0xFF) - yo) * yi
                }
                max = mx
            } else {
                for (i in 0 until n) min[i] = ((data[pos + i].toInt() and 0xFF) - yo) * yi
            }
            pos += need
            traces += Trace(ch, pre, min, max)
        }
        return Frame(seq, traces, kind)
    }

    private fun indexOf(data: ByteArray, b: Byte, from: Int): Int {
        for (i in from until data.size) if (data[i] == b) return i
        return -1
    }

    /** ACQ:SETT? 的 26 个字段（以 | 分隔）。 */
    fun parseSettings(line: String): ScopeSettings? {
        val f = line.trim().split('|')
        if (f.size < 20) return null
        fun s(i: Int) = f.getOrNull(i)?.trim()?.trim('"')
        fun channel(base: Int) = ChannelSettings(
            enabled = bool(s(base)) ?: false,
            acCoupled = s(base + 1)?.uppercase()?.startsWith("AC") ?: false,
            probe = num(s(base + 2)) ?: 1.0,
            scale = num(s(base + 3)) ?: 1.0,
            offset = num(s(base + 4)) ?: 0.0,
        )
        return ScopeSettings(
            timeScale = num(s(0)) ?: return null,
            timeOffset = num(s(1)) ?: 0.0,
            triggerSource = s(2)?.removePrefix("CHAN")?.toIntOrNull() ?: 1,
            triggerRising = s(3)?.uppercase()?.startsWith("NEG") != true,
            triggerLevel = num(s(4)),
            noiseReject = bool(s(5)) ?: false,
            triggerPosition = num(s(6)) ?: 50.0,
            memoryDepth = num(s(7))?.toInt(),
            channels = listOf(channel(10), channel(15)),
            triggerMode = s(20) ?: "EDGE",
        )
    }

    val SETTINGS_FIELDS = listOf(
        "TIM:SCAL?", "TIM:OFFS?", "TRIG:EDGE:SOUR?", "TRIG:EDGE:SLOP?", "TRIG:EDGE:LEV?",
        "TRIG:EDGE:NREJ?", "TRIG:POS?", "ACQ:MDEP?", "ACQ:ROLL?", "ACQ:INT?",
        "CHAN1:DISP?", "CHAN1:COUP?", "CHAN1:PROB?", "CHAN1:SCAL?", "CHAN1:OFFS?",
        "CHAN2:DISP?", "CHAN2:COUP?", "CHAN2:PROB?", "CHAN2:SCAL?", "CHAN2:OFFS?",
        "TRIG:MODE?",
    )

    /** ACQ:STAT?（以 | 分隔）。 */
    fun parseStatus(line: String): ScopeStatus? {
        val f = line.trim().split('|')
        if (f.size < 2) return null
        val state = f[0].trim().trim('"').uppercase()
        if (state == "NAN") return null
        return ScopeStatus(triggerState = state, sampleRate = num(f.getOrNull(2)))
    }

    val STATUS_FIELDS = listOf("TRIG:STAT?", "TRIG:SWE?", "ACQ:SRAT?")

    fun parseDeviceInfo(idn: String?, cap: String?): DeviceInfo {
        val raw = LinkedHashMap<String, String>()
        val c = cap?.trim().orEmpty()
        if (c.contains('=')) {
            for (field in c.split(',')) {
                val eq = field.indexOf('=')
                if (eq > 0) raw[field.substring(0, eq).trim()] = field.substring(eq + 1).trim()
            }
        }
        val parts = idn?.split(',')?.map { it.trim() }.orEmpty()
        return DeviceInfo(
            idn = idn?.trim().orEmpty(),
            model = raw["MODEL"] ?: parts.getOrNull(1).orEmpty(),
            firmware = raw["FW"] ?: parts.getOrNull(3).orEmpty(),
            channels = raw["CHAN"]?.toIntOrNull() ?: 2,
            maxRecord = raw["REC"]?.toIntOrNull(),
            caps = cap?.trim().orEmpty(),
        )
    }

    /** WAV:MEAS?: 逗号分隔字段。 */
    fun parseMeasurements(line: String): Measurements? {
        val f = line.trim().split(',')
        if (f.size < 9) return null
        return Measurements(
            frequency = num(f[0]), vpp = num(f[1]), rms = num(f[2]), period = num(f[3]),
            mean = num(f[4]), min = num(f[5]), max = num(f[6]), acRms = num(f[7]), duty = num(f[8]),
            amplitude = num(f.getOrNull(12)), top = num(f.getOrNull(13)), bottom = num(f.getOrNull(14)),
        )
    }

    fun meterFunction(name: String?): MeterFunction? {
        val n = name?.trim()?.trim('"')?.uppercase() ?: return null
        return when {
            n.startsWith("VOLT AC") || n.startsWith("MVOLT AC") -> MeterFunction.VAC
            n.startsWith("VOLT") || n.startsWith("MVOLT") -> MeterFunction.VDC
            n.startsWith("CURR AC") || n.startsWith("MCURR AC") -> MeterFunction.AAC
            n.startsWith("CURR") || n.startsWith("MCURR") -> MeterFunction.ADC
            n.startsWith("RES") -> MeterFunction.OHM
            n.startsWith("CONT") -> MeterFunction.CONT
            n.startsWith("DIOD") -> MeterFunction.DIODE
            n.startsWith("CAP") -> MeterFunction.CAP
            n.startsWith("TEMP") -> MeterFunction.TEMP
            else -> null
        }
    }
}

// ------------------------------------------------------------------ 单位与档位

object Units {
    private val prefixes = listOf(
        1e12 to "T", 1e9 to "G", 1e6 to "M", 1e3 to "k", 1.0 to "",
        1e-3 to "m", 1e-6 to "µ", 1e-9 to "n", 1e-12 to "p")

    /** 带工程前缀的格式化，如 1.234 kHz、500 µs。 */
    fun format(value: Double?, unit: String, digits: Int = 3): String {
        if (value == null || value.isNaN() || value.isInfinite()) return "--"
        if (value == 0.0) return "0 $unit"
        val a = abs(value)
        val (scale, prefix) = prefixes.firstOrNull { a >= it.first * 0.9995 } ?: prefixes.last()
        val scaled = value / scale
        val intDigits = floor(log10(abs(scaled))).toInt() + 1
        val decimals = (digits - intDigits).coerceIn(0, 6)
        return String.format(Locale.ROOT, "%.${decimals}f %s%s", scaled, prefix, unit)
    }

    /** 读取用户输入的数值，支持 "1.5k"、"4u7"、"100m"。 */
    fun parse(text: String): Double? {
        var t = text.trim().replace(',', '.').replace("µ", "u").replace(" ", "")
        if (t.isEmpty()) return null
        Regex("^([0-9]+)([pnumkMG])([0-9]+)$").find(t)?.let { m ->
            t = m.groupValues[1] + "." + m.groupValues[3] + m.groupValues[2]
        }
        val m = Regex("^([-+]?[0-9]*\\.?[0-9]+(?:[eE][-+]?[0-9]+)?)([a-zA-Z%°Ω]*)$").find(t) ?: return null
        val v = m.groupValues[1].toDoubleOrNull() ?: return null
        return v * when (m.groupValues[2].firstOrNull()) {
            'p' -> 1e-12; 'n' -> 1e-9; 'u' -> 1e-6; 'm' -> 1e-3
            'k', 'K' -> 1e3; 'M' -> 1e6; 'G' -> 1e9
            else -> 1.0
        }
    }

    /** SCPI 数值文本（不受系统语言环境影响）。 */
    fun scpi(value: Double): String = String.format(Locale.ROOT, "%.6g", value)
}

/** 1-2-5 档位阶梯。 */
object Ladders {
    val TIMES = doubleArrayOf(1e-9, 2e-9, 5e-9, 1e-8, 2e-8, 5e-8, 1e-7, 2e-7, 5e-7,
        1e-6, 2e-6, 5e-6, 1e-5, 2e-5, 5e-5, 1e-4, 2e-4, 5e-4,
        1e-3, 2e-3, 5e-3, 1e-2, 2e-2, 5e-2, 1e-1, 2e-1, 5e-1, 1.0, 2.0, 5.0, 10.0)
    val VOLTS = doubleArrayOf(1e-3, 2e-3, 5e-3, 1e-2, 2e-2, 5e-2, 0.1, 0.2, 0.5,
        1.0, 2.0, 5.0, 10.0, 20.0, 50.0, 100.0)

    fun step125(value: Double, dir: Int): Double {
        val v = if (value > 0) value else 1.0
        val decade = Math.pow(10.0, floor(log10(v)))
        val mant = v / decade
        val ladder = doubleArrayOf(1.0, 2.0, 5.0, 10.0)
        return if (dir > 0) (ladder.firstOrNull { it > mant * 1.0001 } ?: 10.0) * decade
        else (ladder.lastOrNull { it < mant * 0.9999 } ?: 0.5) * decade
    }

    fun nearestTime(seconds: Double): Double = nearest(TIMES, seconds)
    fun nearestVolts(v: Double): Double = nearest(VOLTS, v)
    private fun nearest(table: DoubleArray, value: Double): Double =
        table.minByOrNull { abs(Math.log10(it / value.coerceAtLeast(1e-12))) } ?: value
}
