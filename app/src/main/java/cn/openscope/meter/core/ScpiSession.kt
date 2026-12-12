package cn.openscope.meter.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

/**
 * SCPI 请求/应答会话。所有交互由公平互斥锁串行化；超时后下一次交互先用
 * *ESE 标记法重新同步数据流（与 zoyi_gui 桌面端相同的方案）。
 */
class ScpiSession(private val transport: Transport) {
    private val reader = ReplyReader(transport)
    private val mutex = Mutex()
    private var dirty = false
    private var token = 170

    private val _log = MutableSharedFlow<String>(
        extraBufferCapacity = 200, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val log: SharedFlow<String> = _log

    val description: String get() = transport.description

    fun note(line: String) { _log.tryEmit(line) }

    /** 发送切换模式的命令后关闭链路：主机会重新枚举 USB，命令已写入即生效。 */
    suspend fun commandThenClose(cmd: String) = mutex.withLock {
        prepare()
        send(listOf(cmd))
        delay(300)
        transport.close()
    }

    /** 发送设置类命令。 */
    suspend fun command(cmd: String, checkError: Boolean = false) = mutex.withLock {
        prepare()
        send(if (checkError) listOf("*CLS", cmd) else listOf(cmd))
        if (checkError) drainErrors(cmd)
    }

    /** 一次写入多条设置命令。 */
    suspend fun commands(cmds: List<String>) = mutex.withLock {
        if (cmds.isEmpty()) return@withLock
        prepare()
        send(cmds)
    }

    /** 文本查询。超时返回 null；不支持的查询通常回答 "NAN"。 */
    suspend fun query(cmd: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): String? = mutex.withLock {
        prepare()
        send(listOf(cmd))
        when (val r = receive(cmd, timeoutMs)) {
            is Reply.Text -> r.line.trim()
            is Reply.Block -> { note("! $cmd 返回了二进制块"); null }
            null -> null
        }
    }

    /** 二进制块查询，可带前置设置命令（如 WAV:SNAP 后再 WAV:FRAM?）。 */
    suspend fun queryBlock(cmd: String, timeoutMs: Long, before: List<String> = emptyList()): ByteArray? = mutex.withLock {
        prepare()
        send(before + cmd)
        when (val r = receive(cmd, timeoutMs)) {
            is Reply.Block -> r.data
            is Reply.Text -> {
                if (r.line.trim() != "NAN") note("! $cmd: 非预期的文本 '${r.line.take(60)}'")
                null
            }
            null -> null
        }
    }

    /** 发送命令并用 *OPC? 等待仪表完成（切换档位/量程时用）。 */
    suspend fun operation(cmd: String, timeoutMs: Long = 10_000): List<String> = mutex.withLock {
        prepare()
        send(listOf("*CLS", cmd, "*OPC?"))
        receive("*OPC?", timeoutMs)
        readErrorsLocked()
    }

    /** 发送命令并返回错误队列中的非 0 项。 */
    suspend fun commandResult(cmd: String): List<String> = mutex.withLock {
        prepare()
        send(listOf("*CLS", cmd))
        readErrorsLocked()
    }

    private suspend fun readErrorsLocked(): List<String> {
        val out = mutableListOf<String>()
        repeat(8) {
            send(listOf("SYST:ERR?"))
            val line = (receive("SYST:ERR?", DEFAULT_TIMEOUT_MS) as? Reply.Text)?.line?.trim() ?: return out
            if (line.startsWith("0") || line.startsWith("+0")) return out
            out += line
        }
        return out
    }

    private suspend fun drainErrors(after: String) {
        readErrorsLocked().forEach { _log.tryEmit("! $after: $it") }
    }

    fun close() { transport.close() }

    // ------------------------------------------------------------------ internals

    private suspend fun prepare() { if (dirty) resync() }

    private suspend fun send(lines: List<String>) {
        val text = lines.joinToString(separator = "\n", postfix = "\n")
        transport.write(text.toByteArray(Charsets.ISO_8859_1))
    }

    private suspend fun receive(cmd: String, timeoutMs: Long): Reply? {
        var done = false
        try {
            val r = withTimeout(timeoutMs) { reader.readReply() }
            done = true
            return r
        } catch (e: TimeoutCancellationException) {
            note("! $cmd 超时 (${timeoutMs} ms)")
            return null
        } finally {
            if (!done) dirty = true
        }
    }

    private suspend fun resync() {
        for (attempt in 1..3) {
            token = if (token >= 254) 171 else token + 1
            val marker = token.toString()
            reader.discardBuffered()
            transport.write("*ESE $marker\n*ESE?\n*ESE?\n".toByteArray(Charsets.ISO_8859_1))
            try {
                withTimeout(RESYNC_TIMEOUT_MS) {
                    var hits = 0
                    while (hits < 2) {
                        val line = reader.readLine().trim()
                        hits = if (line == marker) hits + 1 else 0
                    }
                }
                transport.write("*ESE 0\n".toByteArray(Charsets.ISO_8859_1))
                dirty = false
                note(". 链路已重新同步")
                return
            } catch (e: TimeoutCancellationException) {
                note("! 重新同步第 $attempt 次未收到标记")
            } catch (e: CancellationException) {
                throw e
            }
        }
        throw LinkClosedException("仪表停止应答")
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 2000L
        const val RESYNC_TIMEOUT_MS = 3000L
    }
}
