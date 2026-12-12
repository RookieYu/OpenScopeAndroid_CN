package cn.openscope.meter.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import cn.openscope.meter.core.Frame
import cn.openscope.meter.core.ScopeSettings
import cn.openscope.meter.core.Trace

@Composable
fun WaveformView(
    frame: Frame?,
    settings: ScopeSettings?,
    modifier: Modifier = Modifier,
    showCh1: Boolean = true,
    showCh2: Boolean = true,
    persistence: Boolean = false,
    onTriggerDrag: ((Float) -> Unit)? = null,
    onDoubleTap: (() -> Unit)? = null,
) {
    val s = settings
    Box(modifier) {
        Canvas(Modifier.fillMaxSize()
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { onDoubleTap?.invoke() }) }
            .pointerInput(Unit) {
                detectDragGestures { change, _ ->
                    if (size.width > 0f) onTriggerDrag?.invoke(change.position.x / size.width)
                }
            }) {
            drawGrid()

            // 触发点竖线
            val trigX = size.width * ((s?.triggerPosition ?: 50.0) / 100.0).toFloat()
            drawLine(Palette.trigger.copy(alpha = 0.55f), Offset(trigX, 0f),
                Offset(trigX, size.height), 1.5f)

            // 各通道零电平线 + 触发电平线
            listOf(1, 2).forEach { ch ->
                if (s == null || !s.channel(ch).enabled) return@forEach
                if (ch == 1 && !showCh1) return@forEach
                if (ch == 2 && !showCh2) return@forEach
                val c = s.channel(ch)
                val yZero = size.height / 2f - (c.offset / c.scale).toFloat() * (size.height / 8f)
                drawLine(colorFor(ch).copy(alpha = 0.22f), Offset(0f, yZero),
                    Offset(size.width, yZero), 1f)
            }
            s?.triggerLevel?.let { level ->
                val c = s.channel(s.triggerSource)
                val y = size.height / 2f - ((level + c.offset) / c.scale).toFloat() * (size.height / 8f)
                if (y in 0f..size.height) {
                    drawLine(Palette.trigger.copy(alpha = 0.38f), Offset(0f, y),
                        Offset(size.width, y), 1f)
                }
            }

            frame ?: return@Canvas
            for (trace in frame.traces) {
                val ch = trace.channel
                if (s != null && !s.channel(ch).enabled) continue
                if (ch == 1 && !showCh1) continue
                if (ch == 2 && !showCh2) continue
                drawTrace(trace, s, colorFor(ch).copy(alpha = if (persistence) 0.92f else 1f))
            }
        }
    }
}

/** 10×8 主网格 + 每格 5 等分的细网格 + 中心十字线。 */
private fun DrawScope.drawGrid() {
    val dx = size.width / 10f
    val dy = size.height / 8f
    for (i in 0..50) {
        val x = i * dx / 5f
        drawLine(Palette.gridMinor, Offset(x, 0f), Offset(x, size.height), 0.5f)
    }
    for (i in 0..40) {
        val y = i * dy / 5f
        drawLine(Palette.gridMinor, Offset(0f, y), Offset(size.width, y), 0.5f)
    }
    for (i in 0..10) {
        val x = i * dx
        drawLine(Palette.grid, Offset(x, 0f), Offset(x, size.height), 1f)
    }
    for (i in 0..8) {
        val y = i * dy
        drawLine(Palette.grid, Offset(0f, y), Offset(size.width, y), 1f)
    }
    drawLine(Palette.grid, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), 1f)
    drawLine(Palette.grid, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1f)
}

private fun colorFor(ch: Int): Color = if (ch == 1) Palette.ch1 else Palette.ch2

private fun DrawScope.drawTrace(trace: Trace, s: ScopeSettings?, color: Color) {
    val n = trace.count
    if (n < 2) return
    val span = (trace.dt * n).toFloat()
    if (span <= 0f || size.width <= 0f) return
    val xPerSec = size.width / span
    val scale = (s?.channel(trace.channel)?.scale ?: trace.pre.voltsPerDiv).coerceAtLeast(1e-9)
    val offset = s?.channel(trace.channel)?.offset ?: 0.0
    val t0 = trace.t0

    val path = Path()
    for (i in 0 until n) {
        val x = ((trace.timeAt(i) - t0).toFloat()) * xPerSec
        val div = (trace.min[i].toDouble() + offset) / scale
        val y = size.height / 2f - div.toFloat() * (size.height / 8f)
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    drawPath(path, color, style = Stroke(width = 2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}
