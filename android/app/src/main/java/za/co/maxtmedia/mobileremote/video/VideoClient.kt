package za.co.maxtmedia.mobileremote.video

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Receives the screen as H.264 video from the helper on the computer (see linux/video/PROTOCOL.md).
 * Plain Kotlin with no Android parts, so it can be tested on the computer.
 */
class VideoClient(
    private val host: String,
    private val port: Int,
    private val password: String,
    private val want: Want,
    private val listener: Listener,
) {
    /** What to ask the computer for. */
    data class Want(val fps: Int, val kbps: Int, val maxWidth: Int, val maxHeight: Int)

    interface Listener {
        /** The decoder's setup data (SPS and PPS, each with a start code). Comes before the first frame. */
        fun onSetup(sps: ByteArray, pps: ByteArray)
        /** One whole frame, with start codes. */
        fun onFrame(data: ByteArray, key: Boolean, timeUs: Long)
    }

    /** The helper answered, but won't send video. Trying again won't help. */
    class Refused(message: String) : IOException(message)

    @Volatile var bytesIn = 0L; private set
    @Volatile private var closed = false
    private val socket = Socket()
    private lateinit var input: DataInputStream
    private var lengthSize = 4

    /** Connects and logs in. Blocks. */
    fun connect(timeoutMs: Int = 3000) {
        // A small receive buffer: on a slow network, old frames must not pile up between us and the computer.
        socket.receiveBufferSize = 256 * 1024
        socket.tcpNoDelay = true
        socket.connect(InetSocketAddress(host, port), timeoutMs)
        socket.soTimeout = 5000 // the recorder sends all the time, so silence means it's gone
        input = DataInputStream(BufferedInputStream(socket.getInputStream(), 1 shl 16))
        val hello = ByteArray(20).also { input.readFully(it) }
        if (String(hello, 0, 4, Charsets.US_ASCII) != "MRV1") throw Refused("Not a Mobile Remote video helper")
        socket.getOutputStream().apply { write(login(hello, password, want)); flush() }
        when (val answer = input.readUnsignedByte()) {
            0 -> {}
            1 -> throw Refused("Video: wrong password")
            2 -> throw Refused("Video: the computer can't record its screen")
            3 -> throw IOException("Video: another phone is watching")
            else -> throw Refused("Video: unknown answer $answer")
        }
    }

    /** Reads video until the connection ends. Blocks. */
    fun run() {
        try {
            val head = ByteArray(9).also { input.readFully(it) }
            if (String(head, 0, 3, Charsets.US_ASCII) != "FLV") throw IOException("Video: not FLV")
            skip(ByteBuffer.wrap(head, 5, 4).int - 9)
            while (!closed) {
                input.readInt() // size of the previous tag
                val type = input.readUnsignedByte() and 0x1F
                val size = u24()
                val low = u24()
                val timeMs = low or (input.readUnsignedByte() shl 24)
                u24() // stream id
                if (size > MAX_TAG) throw IOException("Video: frame too big")
                bytesIn += size + 15
                if (type != TAG_VIDEO || size < 5) { skip(size); continue }
                val body = ByteArray(size).also { input.readFully(it) }
                if (body[0].toInt() and 0x0F != CODEC_H264) throw IOException("Video: not H.264")
                when (body[1].toInt()) {
                    0 -> setup(body)
                    1 -> listener.onFrame(withStartCodes(body, 5, lengthSize), (body[0].toInt() and 0xF0) == 0x10, timeMs * 1000L)
                }
            }
        } catch (e: IOException) {
            if (!closed) throw e
        }
    }

    fun close() {
        closed = true
        runCatching { socket.close() }
    }

    private fun u24() = (input.readUnsignedShort() shl 8) or input.readUnsignedByte()

    private fun skip(n: Int) {
        var left = n
        while (left > 0) {
            val s = input.skipBytes(left)
            if (s == 0) { input.readByte(); left-- } else left -= s
        }
    }

    /** Reads the "avcC" block: version, profile (3), length size, then the SPS and PPS lists. */
    private fun setup(body: ByteArray) {
        try {
            val b = ByteBuffer.wrap(body, 5, body.size - 5)
            repeat(4) { b.get() }
            lengthSize = (b.get().toInt() and 3) + 1
            val sps = parameterSets(b, b.get().toInt() and 0x1F)
            val pps = parameterSets(b, b.get().toInt() and 0xFF)
            listener.onSetup(sps, pps)
        } catch (_: java.nio.BufferUnderflowException) {
            throw IOException("Video: bad setup data")
        }
    }

    private fun parameterSets(b: ByteBuffer, count: Int): ByteArray {
        var out = ByteArray(0)
        repeat(count) {
            val one = ByteArray(b.short.toInt() and 0xFFFF).also { b.get(it) }
            out += START_CODE + one
        }
        return out
    }

    companion object {
        private const val TAG_VIDEO = 9
        private const val CODEC_H264 = 7
        private const val MAX_TAG = 8 * 1024 * 1024
        private val START_CODE = byteArrayOf(0, 0, 0, 1)

        /** Proves we know the password without sending it, then says what we'd like. */
        fun login(hello: ByteArray, password: String, want: Want): ByteArray {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(password.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            return ByteBuffer.allocate(41)
                .put(mac.doFinal(hello))
                .put(want.fps.toByte()).putInt(want.kbps)
                .putShort(want.maxWidth.toShort()).putShort(want.maxHeight.toShort())
                .array()
        }

        /** FLV puts a length before each part of a frame; Android's decoder wants start codes instead. */
        fun withStartCodes(body: ByteArray, from: Int, lengthSize: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream(body.size + 16)
            var p = from
            while (p + lengthSize <= body.size) {
                var n = 0
                repeat(lengthSize) { n = (n shl 8) or (body[p++].toInt() and 0xFF) }
                if (n < 0 || n > body.size - p) throw EOFException("Video: broken frame")
                out.write(START_CODE)
                out.write(body, p, n)
                p += n
            }
            return out.toByteArray()
        }
    }
}
