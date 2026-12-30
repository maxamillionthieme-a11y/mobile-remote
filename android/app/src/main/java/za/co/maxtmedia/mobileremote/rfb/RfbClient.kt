package za.co.maxtmedia.mobileremote.rfb

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.LinkedBlockingQueue
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * A small VNC (RFB 3.8) client, written for wayvnc.
 *
 * Plain Kotlin with no Android parts, so it can be tested on the computer.
 * Pictures arrive in [Framebuffer]; the caller is told through [Listener].
 *
 * Login: VeNCrypt with TLS + username/password (what wayvnc offers when a password is set),
 * or no login at all when the server allows that.
 */
class RfbClient(
    private val host: String,
    private val port: Int,
    private val username: String,
    private val password: String,
    /** SHA-256 of the server's certificate that we trusted last time, or null the first time. */
    private val pinnedFingerprint: String?,
    private val jpeg: JpegDecoder,
    private val listener: Listener,
) {
    interface Listener {
        /** Called after the screen size is known (first time and every time it changes). */
        fun onResize(width: Int, height: Int)
        /** Called after every complete screen update, with the area that changed. */
        fun onFrame(x: Int, y: Int, w: Int, h: Int)
        fun onClipboard(text: String) {}
        fun onBell() {}
    }

    /** Thrown when the server's certificate is not the one we trusted before (or is new). */
    class UntrustedCertificate(val fingerprint: String, val firstTime: Boolean) :
        IOException(if (firstTime) "New computer: check its fingerprint" else "This computer's certificate changed")

    class AuthFailed(message: String) : IOException(message)

    val framebuffer = Framebuffer()
    var desktopName = ""
        private set

    /** Bytes received so far, for the speed readout. */
    @Volatile var bytesIn = 0L
        private set

    /** 0 = smallest/blurriest, 9 = best. */
    @Volatile var jpegQuality = 6

    /** True while the picture comes from somewhere else (video): stop asking for updates. */
    @Volatile var paused = false
        set(v) {
            val resume = field && !v
            field = v
            if (resume) requestUpdate(incremental = false)
        }

    private var socket: Socket? = null
    private lateinit var input: DataInputStream
    private lateinit var output: DataOutputStream
    private val sendQueue = LinkedBlockingQueue<ByteArray>()
    private var writer: Thread? = null
    @Volatile private var closed = false
    private val decoder = Decoders(jpeg)

    // ---------- connecting ----------

    /** Connects and logs in. Blocks; call from a background thread. */
    fun connect(timeoutMs: Int = 8000) {
        val s = Socket()
        s.tcpNoDelay = true
        s.connect(InetSocketAddress(host, port), timeoutMs)
        s.soTimeout = timeoutMs
        socket = s
        useStreams(s.getInputStream(), s.getOutputStream())

        // Version
        val version = String(readBytes(12), Charsets.US_ASCII)
        if (!version.startsWith("RFB ")) throw IOException("Not a VNC server")
        output.write("RFB 003.008\n".toByteArray(Charsets.US_ASCII)); output.flush()

        // Security
        val count = input.readUnsignedByte()
        if (count == 0) throw IOException("Server refused: " + readReason())
        val types = IntArray(count) { input.readUnsignedByte() }
        when {
            VENCRYPT in types && (password.isNotEmpty() || NONE !in types) -> {
                output.write(VENCRYPT); output.flush()
                veNCrypt()
            }
            NONE in types -> {
                output.write(NONE); output.flush()
            }
            else -> throw IOException("This server wants a login type the app doesn't know (${types.joinToString()}). Run the Linux setup script.")
        }
        val result = input.readInt()
        if (result != 0) throw AuthFailed(runCatching { readReason() }.getOrDefault("Wrong username or password"))

        // ClientInit (shared = true) and ServerInit
        output.write(1); output.flush()
        val w = input.readUnsignedShort()
        val h = input.readUnsignedShort()
        readBytes(16) // server pixel format: we replace it with our own below
        desktopName = String(readBytes(input.readInt()), Charsets.UTF_8)
        framebuffer.resize(w, h)

        socket?.soTimeout = 0
        startWriter()
        sendPixelFormat()
        sendEncodings()
        listener.onResize(w, h)
        requestUpdate(incremental = false)
    }

    private fun veNCrypt() {
        val major = input.readUnsignedByte(); val minor = input.readUnsignedByte()
        if (major != 0 || minor < 2) throw IOException("Old VeNCrypt version $major.$minor")
        output.write(byteArrayOf(0, 2)); output.flush()
        if (input.readUnsignedByte() != 0) throw IOException("Server refused VeNCrypt 0.2")
        val n = input.readUnsignedByte()
        val subtypes = IntArray(n) { input.readInt() }
        val chosen = when {
            X509_PLAIN in subtypes -> X509_PLAIN
            X509_NONE in subtypes -> X509_NONE
            PLAIN in subtypes -> PLAIN
            else -> throw IOException("No usable login type (${subtypes.joinToString()})")
        }
        output.writeInt(chosen); output.flush()
        if (chosen == X509_PLAIN || chosen == X509_NONE) {
            if (input.readUnsignedByte() != 1) throw IOException("Server refused TLS")
            startTls()
        }
        if (chosen == X509_PLAIN || chosen == PLAIN) {
            val u = username.toByteArray(Charsets.UTF_8)
            val p = password.toByteArray(Charsets.UTF_8)
            output.writeInt(u.size); output.writeInt(p.size)
            output.write(u); output.write(p); output.flush()
        }
    }

    private fun startTls() {
        var seen: X509Certificate? = null
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String?) {
                seen = chain[0]
                val fp = fingerprint(chain[0])
                if (pinnedFingerprint == null || !pinnedFingerprint.equals(fp, ignoreCase = true)) {
                    throw UntrustedCertificate(fp, pinnedFingerprint == null)
                }
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf(trust), SecureRandom())
        val plain = socket!!
        val tls = ctx.socketFactory.createSocket(plain, host, port, true) as SSLSocket
        tls.useClientMode = true
        try {
            tls.startHandshake()
        } catch (e: IOException) {
            // The handshake wraps our own exception; dig it back out so the app can ask the user.
            var c: Throwable? = e
            while (c != null) {
                if (c is UntrustedCertificate) throw c
                c = c.cause
            }
            if (seen != null && pinnedFingerprint == null) throw UntrustedCertificate(fingerprint(seen!!), true)
            throw e
        }
        socket = tls
        useStreams(tls.inputStream, tls.outputStream)
    }

    private fun useStreams(i: InputStream, o: OutputStream) {
        val counting = object : InputStream() {
            override fun read(): Int = i.read().also { if (it >= 0) bytesIn++ }
            override fun read(b: ByteArray, off: Int, len: Int): Int =
                i.read(b, off, len).also { if (it > 0) bytesIn += it }
            override fun available(): Int = i.available()
        }
        input = DataInputStream(BufferedInputStream(counting, 1 shl 16))
        output = DataOutputStream(BufferedOutputStream(o, 8192))
    }

    // ---------- the receive loop ----------

    /** Optional trace of what the server sends, for tests and debugging. */
    var log: ((String) -> Unit)? = null

    /** Reads messages from the server until the connection closes. Blocks; call from a background thread. */
    fun runLoop() {
        try {
            while (!closed) {
                when (val type = input.readUnsignedByte()) {
                    0 -> readFramebufferUpdate()
                    1 -> { // colour map: we use true colour, so just skip it
                        input.readUnsignedByte(); input.readUnsignedShort()
                        readBytes(input.readUnsignedShort() * 6)
                    }
                    2 -> listener.onBell()
                    3 -> {
                        readBytes(3)
                        val len = input.readInt()
                        val text = String(readBytes(len), Charsets.ISO_8859_1)
                        listener.onClipboard(text)
                    }
                    else -> throw IOException("Unknown message from server: $type")
                }
            }
        } catch (e: IOException) {
            if (!closed) throw e
        }
    }

    private fun readFramebufferUpdate() {
        input.readUnsignedByte()
        val rects = input.readUnsignedShort()
        val t0 = System.nanoTime(); var decodeNs = 0L
        var minX = Int.MAX_VALUE; var minY = Int.MAX_VALUE; var maxX = 0; var maxY = 0
        var resized = false
        for (i in 0 until rects) {
            val x = input.readUnsignedShort(); val y = input.readUnsignedShort()
            val w = input.readUnsignedShort(); val h = input.readUnsignedShort()
            val enc = input.readInt()
            when (enc) {
                ENC_DESKTOP_SIZE -> {
                    framebuffer.resize(w, h); resized = true
                    listener.onResize(w, h)
                    continue
                }
                ENC_LAST_RECT -> break
            }
            val d0 = System.nanoTime()
            synchronized(framebuffer) {
                decoder.decode(enc, x, y, w, h, input, framebuffer)
            }
            decodeNs += System.nanoTime() - d0
            if (w > 0 && h > 0) {
                minX = minOf(minX, x); minY = minOf(minY, y)
                maxX = maxOf(maxX, x + w); maxY = maxOf(maxY, y + h)
            }
        }
        log?.invoke("update: $rects rects, ${(System.nanoTime() - t0) / 1_000_000} ms, decoding ${decodeNs / 1_000_000} ms, in=${bytesIn / 1024} KB")
        // Ask for the next one straight away so the picture keeps flowing.
        if (!paused) requestUpdate(incremental = !resized)
        if (maxX > minX && maxY > minY) listener.onFrame(minX, minY, maxX - minX, maxY - minY)
    }

    // ---------- sending ----------

    private fun startWriter() {
        writer = Thread({
            try {
                while (!closed) {
                    val msg = sendQueue.take()
                    output.write(msg)
                    if (sendQueue.isEmpty()) output.flush()
                }
            } catch (_: InterruptedException) {
            } catch (_: IOException) {
                close()
            }
        }, "rfb-writer").apply { isDaemon = true; start() }
    }

    private fun send(bytes: ByteArray) {
        if (!closed) sendQueue.offer(bytes)
    }

    private fun sendPixelFormat() {
        // 32 bits, little-endian, 0x00RRGGBB: the same layout as an Android ARGB pixel.
        send(byteArrayOf(
            0, 0, 0, 0,
            32, 24, 0, 1,
            0, 255.toByte(), 0, 255.toByte(), 0, 255.toByte(),
            16, 8, 0,
            0, 0, 0,
        ))
    }

    fun sendEncodings() {
        val encs = intArrayOf(
            ENC_TIGHT, ENC_ZRLE, ENC_COPY_RECT, ENC_RAW,
            ENC_DESKTOP_SIZE, ENC_LAST_RECT,
            -32 + jpegQuality.coerceIn(0, 9), // JPEG quality level
            -256 + 6,                         // compression level
        )
        val b = java.io.ByteArrayOutputStream()
        DataOutputStream(b).apply {
            writeByte(2); writeByte(0); writeShort(encs.size)
            encs.forEach { writeInt(it) }
        }
        send(b.toByteArray())
    }

    /** While [paused]: ask for a single pixel, so the server still tells us when the screen changes size. */
    fun checkSize() = requestUpdate(incremental = false, w = 1, h = 1)

    fun requestUpdate(incremental: Boolean, w: Int = framebuffer.width, h: Int = framebuffer.height) {
        send(byteArrayOf(
            3, if (incremental) 1 else 0,
            0, 0, 0, 0,
            (w shr 8).toByte(), w.toByte(), (h shr 8).toByte(), h.toByte(),
        ))
    }

    /** [buttons]: bit 0 left, 1 middle, 2 right, 3 wheel up, 4 wheel down, 5 wheel left, 6 wheel right. */
    fun sendPointer(x: Int, y: Int, buttons: Int) {
        val cx = x.coerceIn(0, maxOf(0, framebuffer.width - 1))
        val cy = y.coerceIn(0, maxOf(0, framebuffer.height - 1))
        send(byteArrayOf(5, buttons.toByte(), (cx shr 8).toByte(), cx.toByte(), (cy shr 8).toByte(), cy.toByte()))
    }

    fun sendKey(keysym: Int, down: Boolean) {
        send(byteArrayOf(
            4, if (down) 1 else 0, 0, 0,
            (keysym shr 24).toByte(), (keysym shr 16).toByte(), (keysym shr 8).toByte(), keysym.toByte(),
        ))
    }

    fun sendClipboard(text: String) {
        val bytes = text.toByteArray(Charsets.ISO_8859_1)
        val b = java.io.ByteArrayOutputStream()
        DataOutputStream(b).apply { writeByte(6); write(ByteArray(3)); writeInt(bytes.size); write(bytes) }
        send(b.toByteArray())
    }

    fun close() {
        if (closed) return
        closed = true
        writer?.interrupt()
        runCatching { socket?.close() }
    }

    // ---------- helpers ----------

    private fun readBytes(n: Int): ByteArray = ByteArray(n).also { input.readFully(it) }
    private fun readReason(): String = String(readBytes(input.readInt()), Charsets.UTF_8)

    companion object {
        const val NONE = 1
        const val VENCRYPT = 19
        const val PLAIN = 256
        const val X509_NONE = 260
        const val X509_PLAIN = 262

        const val ENC_RAW = 0
        const val ENC_COPY_RECT = 1
        const val ENC_TIGHT = 7
        const val ENC_ZRLE = 16
        const val ENC_DESKTOP_SIZE = -223
        const val ENC_LAST_RECT = -224

        fun fingerprint(cert: X509Certificate): String =
            MessageDigest.getInstance("SHA-256").digest(cert.encoded)
                .joinToString(":") { "%02X".format(it) }
    }
}

/** The remote screen, one int per pixel (0xAARRGGBB). Lock on it while reading or writing. */
class Framebuffer {
    var width = 0; private set
    var height = 0; private set
    var pixels = IntArray(0); private set

    @Synchronized fun resize(w: Int, h: Int) {
        width = w; height = h
        pixels = IntArray(w * h)
    }
}

/** Turns JPEG bytes into pixels. Android (and the Robolectric tests) use BitmapFactory. */
fun interface JpegDecoder {
    /** Decode [data] and write a w×h block into [dest] at (x, y). */
    fun decode(data: ByteArray, dest: Framebuffer, x: Int, y: Int, w: Int, h: Int)
}
