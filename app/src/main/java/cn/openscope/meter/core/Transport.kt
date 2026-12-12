package cn.openscope.meter.core

import java.io.IOException

/** A byte pipe to the instrument (USB CDC, TCP socket, or the demo simulator). */
interface Transport {
    val description: String
    suspend fun write(data: ByteArray)
    /** Reads up to buffer.size bytes; returns the count, 0 when nothing yet, -1 when closed. */
    suspend fun read(buffer: ByteArray): Int
    fun close()
}

/** The link went away (unplugged, mode change, connection closed). */
class LinkClosedException(message: String) : IOException(message)
