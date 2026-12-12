package cn.openscope.meter.core

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.TimeoutException

/**
 * SCPI over the instrument's USB CDC-ACM (虚拟串口) interface, using Android's USB host API
 * directly — no driver library. Reads use queued UsbRequests rather than bulkTransfer(): a
 * timed-out bulkTransfer loses bytes already received and shifts binary block framing.
 */
class UsbTransport private constructor(
    private val connection: UsbDeviceConnection,
    private val control: UsbInterface?,
    private val data: UsbInterface,
    private val inEp: UsbEndpoint,
    private val outEp: UsbEndpoint,
    device: UsbDevice,
) : Transport {
    override val description: String = "USB ${device.productName ?: "OpenOSC"}"

    @Volatile private var closed = false
    private val readLock = Any()
    private val writeLock = Any()
    private val inRequests = ArrayList<UsbRequest>()
    private var pending: ByteBuffer? = null

    override suspend fun write(data: ByteArray) = withContext(Dispatchers.IO) {
        synchronized(writeLock) {
            var off = 0
            while (off < data.size) {
                if (closed) throw LinkClosedException("USB 已关闭")
                val n = minOf(data.size - off, 16 * 1024)
                val chunk = if (off == 0 && n == data.size) data else data.copyOfRange(off, off + n)
                val sent = connection.bulkTransfer(outEp, chunk, chunk.size, 2000)
                if (sent < 0) {
                    if (closed) throw LinkClosedException("USB 已关闭")
                    throw IOException("USB 写入失败：仪表 2 秒内未接收数据，或已脱离 USB 总线（是否重启了？）")
                }
                off += sent
            }
        }
    }

    private fun startReads() {
        repeat(4) {
            val r = UsbRequest()
            if (!r.initialize(connection, inEp)) throw IOException("无法初始化 USB 读取")
            val b = ByteBuffer.allocate(16 * 1024)
            r.clientData = b
            if (!r.queue(b)) throw IOException("无法排队 USB 读取")
            inRequests += r
        }
    }

    override suspend fun read(buffer: ByteArray): Int = withContext(Dispatchers.IO) {
        if (closed) return@withContext -1
        synchronized(readLock) {
            pending?.let { p ->
                val n = minOf(buffer.size, p.remaining())
                p.get(buffer, 0, n)
                if (!p.hasRemaining()) { pending = null; requeue(p) }
                return@withContext n
            }
            val done = try {
                connection.requestWait(50)
            } catch (_: TimeoutException) {
                return@withContext 0
            } catch (e: Exception) {
                if (closed) return@withContext -1
                throw IOException("USB 读取失败：${e.message}")
            } ?: run {
                if (closed) return@withContext -1
                throw IOException("USB 读取失败：仪表已脱离 USB 总线（是否重启了？）")
            }
            val b = done.clientData as? ByteBuffer ?: return@withContext 0
            b.flip()
            val n = minOf(buffer.size, b.remaining())
            b.get(buffer, 0, n)
            if (b.hasRemaining()) pending = b else requeue(b)
            n
        }
    }

    private fun requeue(b: ByteBuffer) {
        if (closed) return
        b.clear()
        val r = inRequests.firstOrNull { it.clientData === b } ?: return
        if (!r.queue(b)) throw IOException("无法重新排队 USB 读取")
    }

    override fun close() {
        if (closed) return
        closed = true
        try { inRequests.forEach { it.cancel(); it.close() } } catch (_: Exception) {}
        try {
            setControlLines(false)
            control?.let { connection.releaseInterface(it) }
            connection.releaseInterface(data)
        } catch (_: Exception) {}
        connection.close()
    }

    private fun setControlLines(dtr: Boolean) {
        val iface = control ?: data
        connection.controlTransfer(0x21, 0x22, if (dtr) 0x03 else 0x00, iface.id, null, 0, 500)
    }

    private fun configure() {
        // SET_LINE_CODING: 115200, 1 停止位, 无校验, 8 数据位
        val coding = byteArrayOf(0x00, 0xC2.toByte(), 0x01, 0x00, 0, 0, 8)
        connection.controlTransfer(0x21, 0x20, 0, (control ?: data).id, coding, coding.size, 500)
        setControlLines(true)
        Thread.sleep(200)
        // 丢弃上次会话遗留的旧数据
        val junk = ByteArray(4096)
        var tries = 0
        while (tries++ < 20 && connection.bulkTransfer(inEp, junk, junk.size, 20) > 0) Unit
        startReads()
    }

    companion object {
        const val VENDOR_ID = 0x0483
        const val PRODUCT_ID = 0x572A

        fun isOpenOsc(d: UsbDevice) = d.vendorId == VENDOR_ID && d.productId == PRODUCT_ID

        fun findDevice(manager: UsbManager): UsbDevice? =
            manager.deviceList.values.firstOrNull { isOpenOsc(it) }

        /** 打开 CDC 数据接口。调用方须已获得 USB 权限。 */
        fun open(manager: UsbManager, device: UsbDevice): UsbTransport {
            var control: UsbInterface? = null
            var data: UsbInterface? = null
            for (i in 0 until device.interfaceCount) {
                val itf = device.getInterface(i)
                when (itf.interfaceClass) {
                    UsbConstants.USB_CLASS_COMM -> if (control == null) control = itf
                    UsbConstants.USB_CLASS_CDC_DATA -> if (data == null) data = itf
                }
            }
            val dataItf = data ?: throw IOException("该设备没有串口 (CDC) 接口")
            var inEp: UsbEndpoint? = null
            var outEp: UsbEndpoint? = null
            for (e in 0 until dataItf.endpointCount) {
                val ep = dataItf.getEndpoint(e)
                if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                if (ep.direction == UsbConstants.USB_DIR_IN) inEp = ep else outEp = ep
            }
            if (inEp == null || outEp == null) throw IOException("串口接口缺少 bulk 端点")
            val conn = manager.openDevice(device) ?: throw IOException("无法打开 USB 设备（权限不足？）")
            control?.let { conn.claimInterface(it, true) }
            if (!conn.claimInterface(dataItf, true)) {
                conn.close()
                throw IOException("无法占用 USB 串口接口")
            }
            val t = UsbTransport(conn, control, dataItf, inEp, outEp, device)
            t.configure()
            return t
        }
    }
}
