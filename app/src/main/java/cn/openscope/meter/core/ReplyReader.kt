package cn.openscope.meter.core

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield

/** One reply from the instrument: a text line, or an IEEE 488.2 definite-length block. */
sealed class Reply {
    data class Text(val line: String) : Reply()
    class Block(val data: ByteArray) : Reply()
}

/**
 * Buffered reader that splits the byte stream into replies.
 * Text replies end in LF (a preceding CR is dropped). A block starts with '#', one digit
 * giving the number of length digits, the length, then the payload plus a trailing LF.
 */
class ReplyReader(private val transport: Transport) {
    private var buf = ByteArray(64 * 1024)
    private var start = 0
    private var end = 0
    private val chunk = ByteArray(64 * 1024)

    fun discardBuffered() { start = 0; end = 0 }

    private suspend fun fill() {
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = transport.read(chunk)
            if (n < 0) throw LinkClosedException("链路已断开")
            if (n == 0) { yield(); continue }
            if (end + n > buf.size) {
                val live = end - start
                if (live + n > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, live + n))
                System.arraycopy(buf, start, buf, 0, live)
                start = 0; end = live
            }
            System.arraycopy(chunk, 0, buf, end, n)
            end += n
            return
        }
    }

    private suspend fun peekByte(): Int {
        while (start >= end) fill()
        return buf[start].toInt() and 0xFF
    }

    suspend fun readLine(): String {
        var scanFrom = start
        while (true) {
            for (i in scanFrom until end) {
                if (buf[i] == '\n'.code.toByte()) {
                    var stop = i
                    if (stop > start && buf[stop - 1] == '\r'.code.toByte()) stop--
                    val line = String(buf, start, stop - start, Charsets.ISO_8859_1)
                    start = i + 1
                    return line
                }
            }
            val offset = end - start
            fill()
            scanFrom = start + offset
        }
    }

    suspend fun readReply(): Reply {
        while (true) {
            val b = peekByte()
            if (b == '\n'.code || b == '\r'.code) { start++; continue }
            if (b != '#'.code) return Reply.Text(readLine())
            return Reply.Block(readBlockBody())
        }
    }

    private suspend fun need(count: Int) { while (end - start < count) fill() }

    private suspend fun readBlockBody(): ByteArray {
        need(2)
        val digits = buf[start + 1].toInt() - '0'.code
        if (digits !in 1..9) {
            start += 2
            return readLine().toByteArray(Charsets.ISO_8859_1)
        }
        need(2 + digits)
        var length = 0L
        for (k in 0 until digits) {
            val d = buf[start + 2 + k].toInt() - '0'.code
            if (d !in 0..9) throw IllegalStateException("错误的二进制块长度")
            length = length * 10 + d
        }
        if (length > 64L * 1024 * 1024) throw IllegalStateException("二进制块过大: $length")
        // zoyi_gui 等块尾的 LF 到齐才交付，避免半块被当成完整帧。
        // 若固件发 CRLF，多出的 CR 由下一次 readReply 作为空行跳过。
        need(2 + digits + length.toInt() + 1)
        start += 2 + digits
        val out = ByteArray(length.toInt())
        var got = 0
        while (got < out.size) {
            if (start >= end) fill()
            val n = minOf(out.size - got, end - start)
            System.arraycopy(buf, start, out, got, n)
            start += n; got += n
        }
        start++ // 块尾 LF
        return out
    }
}
