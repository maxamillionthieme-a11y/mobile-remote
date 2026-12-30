package za.co.maxtmedia.mobileremote

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import za.co.maxtmedia.mobileremote.rfb.Framebuffer
import za.co.maxtmedia.mobileremote.rfb.JpegDecoder
import za.co.maxtmedia.mobileremote.rfb.Keysyms
import za.co.maxtmedia.mobileremote.rfb.RfbClient
import za.co.maxtmedia.mobileremote.video.AutoQuality
import za.co.maxtmedia.mobileremote.video.VideoClient
import za.co.maxtmedia.mobileremote.video.VideoDecoder
import android.view.Surface
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

sealed interface Status {
    data object Connecting : Status
    data object Connected : Status
    data class Reconnecting(val why: String) : Status
    data class Failed(val why: String) : Status
    data class NeedsTrust(val fingerprint: String, val firstTime: Boolean) : Status
}

/** Sticky modifier key: off, on for the next key, or locked on. */
enum class Mod { OFF, ONCE, LOCKED }

/**
 * One live connection to a computer. Keeps the picture, reconnects on its own,
 * and turns taps and typing into mouse and keyboard messages.
 */
class Session(pcIn: Pc, private val store: PcStore, quality: Int) {
    var pc = pcIn; private set
    var status by mutableStateOf<Status>(Status.Connecting); private set
    var fps by mutableIntStateOf(0); private set
    var kbps by mutableIntStateOf(0); private set
    var clipboard by mutableStateOf<String?>(null)

    var ctrl by mutableStateOf(Mod.OFF)
    var alt by mutableStateOf(Mod.OFF)
    var shift by mutableStateOf(Mod.OFF)
    var superKey by mutableStateOf(Mod.OFF)

    var quality = quality
        set(v) { field = v; client?.let { it.jpegQuality = jpegQuality; it.sendEncodings() }; restartVideo() }
    private val jpegQuality get() = if (quality == AUTO) 6 else quality

    /** The picture. Lock on [lock] while drawing it. */
    @Volatile var bitmap: Bitmap? = null; private set
    val lock = Any()
    var width = 0; private set
    var height = 0; private set

    // ---------- video (see video/VideoClient.kt); without it, the picture above is used ----------

    /** True while video is on the screen, so [bitmap] is out of date. */
    @Volatile var videoShowing = false; private set
    /** The user's choice. */
    var videoWanted by mutableStateOf(store.video); private set
    private val videoLock = Object()
    private var surface: Surface? = null       // guarded by videoLock
    private var videoClient: VideoClient? = null // guarded by videoLock
    private var videoRestart = false           // guarded by videoLock

    /** Where the remote mouse is, in desktop pixels. */
    var pointerX = 0f; private set
    var pointerY = 0f; private set
    private var buttons = 0

    /** Told when there is a new picture to draw, or the size changed. */
    var onUpdate: (() -> Unit)? = null

    @Volatile private var client: RfbClient? = null
    @Volatile private var stopped = false
    private var thread: Thread? = null
    private val main = Handler(Looper.getMainLooper())
    private var frames = 0
    private var lastBytes = 0L
    @Volatile private var videoBytes = 0L
    private var ticks = 0

    // wayvnc sends a full screen as ~900 small JPEG tiles; reuse one bitmap for them instead of making ~900.
    private val jpegOpts = BitmapFactory.Options().apply { inMutable = true; inPreferredConfig = Bitmap.Config.ARGB_8888 }
    private val jpeg = JpegDecoder { data, fb, x, y, w, h ->
        val bmp = try {
            BitmapFactory.decodeByteArray(data, 0, data.size, jpegOpts)
        } catch (_: IllegalArgumentException) { // the reused bitmap didn't fit this tile
            jpegOpts.inBitmap = null
            BitmapFactory.decodeByteArray(data, 0, data.size, jpegOpts)
        } ?: throw IOException("Bad JPEG")
        bmp.getPixels(fb.pixels, y * fb.width + x, fb.width, 0, 0, minOf(w, bmp.width), minOf(h, bmp.height))
        // Keep the biggest one around for the next tile.
        if (jpegOpts.inBitmap == null || bmp.allocationByteCount >= jpegOpts.inBitmap!!.allocationByteCount) {
            jpegOpts.inBitmap = bmp
        }
    }

    fun start() {
        stopped = false
        thread = Thread(::runForever, "session").apply { isDaemon = true; start() }
        main.postDelayed(statsTick, 1000)
    }

    fun stop() {
        stopped = true
        main.removeCallbacks(statsTick)
        client?.close()
        thread?.interrupt()
        restartVideo()
    }

    /** The user said yes to this computer's certificate. */
    fun trust(fingerprint: String) {
        pc = pc.copy(fingerprint = fingerprint)
        store.save(pc)
        stop()
        status = Status.Connecting
        start()
    }

    internal var isPreview = false; private set

    /** For ScreenCheck: show a still picture instead of a live connection. */
    internal fun preview(picture: Bitmap?, status: Status) {
        isPreview = true
        synchronized(lock) {
            bitmap = picture
            width = picture?.width ?: 0
            height = picture?.height ?: 0
        }
        pointerX = width * 0.42f; pointerY = height * 0.38f
        this.status = status
        fps = 30; kbps = 412
    }

    fun retry() {
        stop()
        status = Status.Connecting
        start()
    }

    private fun runForever() {
        var wait = 1000L
        var everConnected = false
        while (!stopped) {
            val c = RfbClient(pc.host, pc.port, pc.username, pc.password, pc.fingerprint, jpeg, listener)
            c.jpegQuality = jpegQuality
            client = c
            try {
                c.connect()
                post { status = Status.Connected }
                everConnected = true
                wait = 1000L
                Thread({ runVideo(c) }, "video").apply { isDaemon = true; start() }
                c.runLoop()
                if (!stopped) post { status = Status.Reconnecting("Connection closed") }
            } catch (e: RfbClient.UntrustedCertificate) {
                post { status = Status.NeedsTrust(e.fingerprint, e.firstTime) }
                return
            } catch (e: RfbClient.AuthFailed) {
                post { status = Status.Failed(e.message ?: "Wrong username or password") }
                return
            } catch (e: Exception) {
                if (stopped) return
                val why = explain(e)
                // First connection failing on something permanent: stop and say why.
                if (!everConnected && e !is SocketTimeoutException && e !is ConnectException &&
                    e !is NoRouteToHostException && e !is UnknownHostException
                ) {
                    post { status = Status.Failed(why) }
                    return
                }
                post { status = if (everConnected) Status.Reconnecting(why) else Status.Reconnecting("$why. Trying again…") }
            } finally {
                c.close()
                if (client === c) client = null
                restartVideo() // ends the video thread that belongs to this connection
            }
            try { Thread.sleep(wait) } catch (_: InterruptedException) { return }
            wait = minOf(wait * 2, 8000L)
        }
    }

    fun chooseVideo(on: Boolean) {
        videoWanted = on
        store.video = on
        restartVideo()
    }

    /** The place to draw video, or null when it goes away. */
    fun setVideoSurface(s: Surface?) {
        synchronized(videoLock) { surface = s }
        restartVideo()
    }

    /** Ends the current video, if any; [runVideo] then starts again with the settings as they are now. */
    private fun restartVideo() = synchronized(videoLock) {
        videoRestart = true
        videoClient?.close()
        videoLock.notifyAll()
    }

    /**
     * Plays video for as long as [c] is connected. Whenever there is no video (the computer has no helper,
     * the phone can't play it, the network dropped it), the picture mode carries on by itself.
     */
    private fun runVideo(c: RfbClient) {
        var failures = 0
        val auto = AutoQuality()
        fun pictureMode() {
            videoShowing = false
            if (client === c) c.paused = false
            post { onUpdate?.invoke() }
        }
        var again = false // Auto wants another level: keep the last picture up and carry straight on
        while (true) {
            val target: Surface
            synchronized(videoLock) {
                // Things may have changed since `again` was decided.
                if (again && (stopped || client !== c || surface == null || !videoWanted)) { again = false; pictureMode() }
                while (!stopped && client === c && (surface == null || !videoWanted)) videoLock.wait()
                if (stopped || client !== c) return
                target = surface!!
                videoRestart = false
            }
            if (pc.password.isEmpty()) return
            val started = System.currentTimeMillis()
            again = false
            try {
                again = playVideo(c, target, if (quality == AUTO) auto else null)
            } catch (e: Exception) {
                Log.i("MobileRemote", "No video: ${e.message}")
                // No helper on that computer, or it said no: picture mode until the next connection.
                val giveUp = e is VideoClient.Refused || e is ConnectException || e is SocketTimeoutException && !videoShowing
                if (giveUp && !synchronized(videoLock) { videoRestart }) {
                    synchronized(videoLock) { while (!stopped && client === c && !videoRestart) videoLock.wait() }
                }
            } finally {
                if (!again) pictureMode()
            }
            if (again) { failures = 0; continue }
            synchronized(videoLock) {
                if (videoRestart) failures = 0
                else {
                    failures = if (System.currentTimeMillis() - started > 20_000) 1 else failures + 1
                    videoLock.wait(minOf(1000L shl minOf(failures, 5), 30_000L))
                }
            }
        }
    }

    /** Plays until the video ends. True when [auto] wants it started again at another level. */
    private fun playVideo(c: RfbClient, target: Surface, auto: AutoQuality?): Boolean {
        val level = auto?.level
        val (kbps, fps) = when {
            level != null -> level.kbps to level.fps
            quality <= 2 -> 3_000 to 30
            quality <= 6 -> 10_000 to 60
            else -> 25_000 to 60
        }
        val (w, h, f) = VideoDecoder.best(width, height, fps, level?.size ?: 1.0) ?: throw VideoClient.Refused("this phone can't play it")
        val decoder = VideoDecoder(target, w, h) {
            frames++
            if (!videoShowing) {
                videoShowing = true
                c.paused = true
                post { onUpdate?.invoke() }
            }
        }
        var again = false
        lateinit var v: VideoClient
        val watched = if (auto == null) decoder else object : VideoClient.Listener by decoder {
            override fun onFrame(data: ByteArray, key: Boolean, timeUs: Long) {
                if (again) return
                if (auto.onFrame(System.nanoTime() / 1_000_000, timeUs / 1000, data.size)) {
                    again = true
                    Log.i("MobileRemote", "Video: now asking for ${auto.level}")
                    v.close()
                } else decoder.onFrame(data, key, timeUs)
            }
        }
        v = VideoClient(pc.host, pc.port + 1, pc.password, VideoClient.Want(f, kbps, w, h), watched)
        synchronized(videoLock) {
            if (videoRestart) return false
            videoClient = v
        }
        try {
            auto?.started(f)
            v.connect()
            v.run()
        } catch (e: IOException) {
            if (!synchronized(videoLock) { videoRestart }) auto?.lost(System.nanoTime() / 1_000_000)
            throw e
        } finally {
            videoBytes += v.bytesIn
            synchronized(videoLock) { videoClient = null }
            v.close()
            decoder.close()
        }
        return again && !synchronized(videoLock) { videoRestart }
    }

    private fun explain(e: Exception): String = when (e) {
        is UnknownHostException -> "Can't find ${pc.host}"
        is ConnectException -> "Computer isn't answering. Is the Linux side running?"
        is NoRouteToHostException -> "No route to ${pc.host}. Is Tailscale on?"
        is SocketTimeoutException -> "Timed out reaching ${pc.host}. Is Tailscale on?"
        else -> e.message ?: e.javaClass.simpleName
    }

    private val listener = object : RfbClient.Listener {
        override fun onResize(width: Int, height: Int) {
            synchronized(lock) {
                bitmap = Bitmap.createBitmap(maxOf(1, width), maxOf(1, height), Bitmap.Config.ARGB_8888)
                this@Session.width = width
                this@Session.height = height
            }
            post {
                if (pointerX == 0f && pointerY == 0f) { pointerX = width / 2f; pointerY = height / 2f }
                onUpdate?.invoke()
            }
        }

        override fun onFrame(x: Int, y: Int, w: Int, h: Int) {
            val fb: Framebuffer = client?.framebuffer ?: return
            synchronized(lock) {
                val bmp = bitmap ?: return
                if (bmp.width != fb.width || bmp.height != fb.height) return
                synchronized(fb) {
                    bmp.setPixels(fb.pixels, y * fb.width + x, fb.width, x, y, w, h)
                }
            }
            if (videoShowing) return
            frames++
            main.post { onUpdate?.invoke() }
        }

        override fun onClipboard(text: String) = post { clipboard = text }
    }

    private val statsTick = object : Runnable {
        override fun run() {
            fps = frames; frames = 0
            val b = (client?.bytesIn ?: 0L) + videoBytes + (synchronized(videoLock) { videoClient }?.bytesIn ?: 0L)
            if (videoShowing && ++ticks % 3 == 0) client?.checkSize()
            kbps = (((b - lastBytes).coerceAtLeast(0)) / 1024).toInt()
            lastBytes = b
            main.postDelayed(this, 1000)
        }
    }

    private fun post(block: () -> Unit) { main.post(block) }

    // ---------- mouse ----------

    fun moveTo(x: Float, y: Float) {
        pointerX = x.coerceIn(0f, (width - 1).coerceAtLeast(0).toFloat())
        pointerY = y.coerceIn(0f, (height - 1).coerceAtLeast(0).toFloat())
        client?.sendPointer(pointerX.toInt(), pointerY.toInt(), buttons)
    }

    fun moveBy(dx: Float, dy: Float) = moveTo(pointerX + dx, pointerY + dy)

    fun press(button: Int) { buttons = buttons or button; moveTo(pointerX, pointerY) }
    fun release(button: Int) { buttons = buttons and button.inv(); moveTo(pointerX, pointerY) }
    fun click(button: Int) { press(button); release(button) }
    val isDragging get() = buttons != 0

    /** Positive = scroll down / right. */
    fun scroll(vertical: Int, horizontal: Int = 0) {
        val v = if (vertical > 0) WHEEL_DOWN else WHEEL_UP
        repeat(kotlin.math.abs(vertical)) { click(v) }
        val hz = if (horizontal > 0) WHEEL_RIGHT else WHEEL_LEFT
        repeat(kotlin.math.abs(horizontal)) { click(hz) }
    }

    // ---------- keyboard ----------

    /** Press and release one key, holding any sticky modifiers that are on. */
    fun tapKey(keysym: Int) {
        val c = client ?: return
        val held = activeMods()
        held.forEach { c.sendKey(it, true) }
        c.sendKey(keysym, true)
        c.sendKey(keysym, false)
        held.asReversed().forEach { c.sendKey(it, false) }
        clearOnceMods()
    }

    fun typeText(text: CharSequence) {
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            tapKey(Keysyms.forChar(cp))
            i += Character.charCount(cp)
        }
    }

    fun sendClipboard(text: String) = client?.sendClipboard(text)

    private fun activeMods(): List<Int> = buildList {
        if (ctrl != Mod.OFF) add(Keysyms.CTRL)
        if (alt != Mod.OFF) add(Keysyms.ALT)
        if (shift != Mod.OFF) add(Keysyms.SHIFT)
        if (superKey != Mod.OFF) add(Keysyms.SUPER)
    }

    private fun clearOnceMods() {
        val clear = { m: Mod -> if (m == Mod.ONCE) Mod.OFF else m }
        main.post { ctrl = clear(ctrl); alt = clear(alt); shift = clear(shift); superKey = clear(superKey) }
    }

    /** Ask the PC to shut down (see [sendShutdownCombo]). */
    fun shutDownPc() { client?.let { sendShutdownCombo(it) } }

    /** A modifier tapped on its own (e.g. Super to open the launcher). */
    fun tapModifierAlone(keysym: Int) {
        client?.sendKey(keysym, true); client?.sendKey(keysym, false)
    }

    companion object {
        /** A [quality] that follows the connection (see [AutoQuality]). The others are 1 to 9. */
        const val AUTO = 0

        /** Super+Ctrl+Alt+Shift+Power: `mobileremote setup` binds this to shutdown in Hyprland/Sway. */
        val SHUTDOWN_COMBO = listOf(Keysyms.SUPER, Keysyms.CTRL, Keysyms.ALT, Keysyms.SHIFT)

        fun sendShutdownCombo(c: za.co.maxtmedia.mobileremote.rfb.RfbClient) {
            SHUTDOWN_COMBO.forEach { c.sendKey(it, true) }
            c.sendKey(Keysyms.POWER_OFF, true)
            c.sendKey(Keysyms.POWER_OFF, false)
            SHUTDOWN_COMBO.asReversed().forEach { c.sendKey(it, false) }
        }

        const val LEFT = 1
        const val MIDDLE = 2
        const val RIGHT = 4
        const val WHEEL_UP = 8
        const val WHEEL_DOWN = 16
        const val WHEEL_LEFT = 32
        const val WHEEL_RIGHT = 64
    }
}
