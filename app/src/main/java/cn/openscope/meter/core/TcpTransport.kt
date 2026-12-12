package cn.openscope.meter.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/** 无线模块的原始 SCPI socket（TCP 5025 端口）。 */
class TcpTransport private constructor(
    private val socket: Socket, host: String, port: Int
) : Transport {
    override val description: String = "Wi-Fi $host:$port"
    private val input = socket.getInputStream()
    private val output = socket.getOutputStream()

    override suspend fun write(data: ByteArray) = withContext(Dispatchers.IO) {
        output.write(data); output.flush()
    }

    override suspend fun read(buffer: ByteArray): Int = withContext(Dispatchers.IO) {
        try { input.read(buffer) } catch (e: SocketTimeoutException) { 0 }
    }

    override fun close() { try { socket.close() } catch (_: Exception) {} }

    companion object {
        const val DEFAULT_PORT = 5025

        suspend fun connect(host: String, port: Int = DEFAULT_PORT, timeoutMs: Int = 4000): TcpTransport =
            withContext(Dispatchers.IO) {
                val s = Socket()
                s.tcpNoDelay = true
                s.keepAlive = true
                s.receiveBufferSize = 256 * 1024
                s.connect(InetSocketAddress(host, port), timeoutMs)
                s.soTimeout = 100
                TcpTransport(s, host, port)
            }
    }
}
