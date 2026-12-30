package za.co.maxtmedia.mobileremote.video

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import java.io.IOException

/** Plays H.264 frames onto [surface] with the phone's video chip, always showing the newest one. */
class VideoDecoder(
    private val surface: Surface,
    private val width: Int,
    private val height: Int,
    /** Called for every frame put on the screen, from a background thread. */
    private val onShown: () -> Unit,
) : VideoClient.Listener {
    private var codec: MediaCodec? = null
    private var drain: Thread? = null
    @Volatile private var closed = false
    @Volatile private var broken: Exception? = null

    override fun onSetup(sps: ByteArray, pps: ByteArray) {
        if (codec != null) return // later changes also arrive inside the video itself
        val c = MediaCodec.createDecoderByType(MIME)
        codec = c
        val format = MediaFormat.createVideoFormat(MIME, width, height).apply {
            setByteBuffer("csd-0", java.nio.ByteBuffer.wrap(sps))
            setByteBuffer("csd-1", java.nio.ByteBuffer.wrap(pps))
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4 * 1024 * 1024)
            setInteger(MediaFormat.KEY_PRIORITY, 0) // real time
            if (Build.VERSION.SDK_INT >= 30 && c.codecInfo.getCapabilitiesForType(MIME)
                    .isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
            ) setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        }
        c.configure(format, surface, null, 0)
        c.start()
        drain = Thread({ show(c) }, "video-show").apply { isDaemon = true; start() }
    }

    override fun onFrame(data: ByteArray, key: Boolean, timeUs: Long) {
        val c = codec ?: throw IOException("Video: frame before setup")
        try {
            var i = -1
            var waited = 0
            while (i < 0) {
                broken?.let { throw IOException("Video player stopped", it) }
                if (closed) return
                i = c.dequeueInputBuffer(100_000)
                if (i < 0 && ++waited > 30) throw IOException("Video player is stuck")
            }
            val buf = c.getInputBuffer(i) ?: throw IOException("Video player stopped")
            if (data.size > buf.capacity()) throw IOException("Video: frame too big for this phone")
            buf.clear(); buf.put(data)
            c.queueInputBuffer(i, 0, data.size, timeUs, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
        } catch (e: IllegalStateException) {
            throw IOException("Video player stopped", e)
        }
    }

    private fun show(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        try {
            while (!closed) {
                var newest = c.dequeueOutputBuffer(info, 100_000)
                if (newest < 0) continue
                // Fell behind? Skip straight to the newest finished frame.
                while (true) {
                    val next = c.dequeueOutputBuffer(info, 0)
                    if (next == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (next < 0) continue
                    c.releaseOutputBuffer(newest, false)
                    newest = next
                }
                c.releaseOutputBuffer(newest, true)
                onShown()
            }
        } catch (e: IllegalStateException) { // includes MediaCodec.CodecException
            broken = e
        }
    }

    fun close() {
        closed = true
        runCatching { drain?.join(500) }
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
    }

    companion object {
        private const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC

        /** The biggest picture (up to [most] of the desktop's size) and highest frame rate this phone can play, or null. */
        fun best(width: Int, height: Int, fps: Int, most: Double = 1.0): Triple<Int, Int, Int>? {
            val video = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { !it.isEncoder && it.isHardwareAccelerated && MIME in it.supportedTypes.map(String::lowercase) }
                .mapNotNull { it.getCapabilitiesForType(MIME).videoCapabilities }
            for (share in listOf(1.0, 0.75, 0.5).filter { it <= most }) {
                val w = (width * share).toInt() and 1.inv(); val h = (height * share).toInt() and 1.inv()
                for (f in listOf(fps, 30)) {
                    if (video.any { runCatching { it.areSizeAndRateSupported(w, h, f.toDouble()) }.getOrDefault(false) }) {
                        return Triple(w, h, f)
                    }
                }
            }
            return null
        }
    }
}
