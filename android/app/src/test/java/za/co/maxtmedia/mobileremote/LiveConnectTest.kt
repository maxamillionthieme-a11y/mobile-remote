package za.co.maxtmedia.mobileremote

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import za.co.maxtmedia.mobileremote.rfb.JpegDecoder
import za.co.maxtmedia.mobileremote.rfb.RfbClient
import java.io.File
import java.io.IOException

/**
 * Connects to the real wayvnc on this computer, the same way the phone does,
 * and saves the first full picture to app/build/screens/live.png.
 * Only runs when MR_HOST is set, e.g.:
 *   MR_HOST=100.x.y.z MR_USER=alex MR_PASS=... MR_FP=AB:CD:... gradlew testDebugUnitTest --tests "*LiveConnect*"
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class LiveConnectTest {
    @Test
    fun connectAndGrabFrame() {
        val host = System.getenv("MR_HOST")
        assumeTrue("MR_HOST not set", !host.isNullOrEmpty())

        // Same decoding as Session.kt on the phone.
        var jpegNs = 0L; var jpegs = 0
        val jpeg = JpegDecoder { data, fb, x, y, w, h ->
            val t = System.nanoTime(); jpegs++
            val bmp = BitmapFactory.decodeByteArray(data, 0, data.size) ?: throw IOException("Bad JPEG")
            bmp.getPixels(fb.pixels, y * fb.width + x, fb.width, 0, 0, minOf(w, bmp.width), minOf(h, bmp.height))
            bmp.recycle()
            jpegNs += System.nanoTime() - t
        }
        var frames = 0
        var firstFullAt = 0L
        val started = System.currentTimeMillis()
        lateinit var client: RfbClient
        client = RfbClient(
            host, (System.getenv("MR_PORT") ?: "5900").toInt(),
            System.getenv("MR_USER") ?: "", System.getenv("MR_PASS") ?: "",
            System.getenv("MR_FP"), jpeg,
            object : RfbClient.Listener {
                override fun onResize(width: Int, height: Int) = println("Desktop is ${width}x$height")
                override fun onFrame(x: Int, y: Int, w: Int, h: Int) {
                    frames++
                    if (w == client.framebuffer.width && h == client.framebuffer.height && firstFullAt == 0L) {
                        firstFullAt = System.currentTimeMillis()
                    }
                }
            },
        )
        client.log = { println("  $it") }
        try {
            client.connect()
        } catch (e: RfbClient.UntrustedCertificate) {
            println("FINGERPRINT ${e.fingerprint}")
            throw e
        }
        println("Logged in to '${client.desktopName}'")
        val loop = Thread { runCatching { client.runLoop() }.onFailure { println("Loop ended: $it") } }
        loop.start()

        // Wait for the first full picture, then move the mouse so the screen changes.
        val deadline = System.currentTimeMillis() + 20_000
        while (firstFullAt == 0L && System.currentTimeMillis() < deadline) Thread.sleep(100)
        val fb = client.framebuffer
        client.sendPointer(fb.width / 2, fb.height / 2, 0)
        Thread.sleep(1500)
        client.close()
        loop.join(2000)

        println("JPEG tiles: $jpegs, ${jpegNs / 1_000_000} ms")
        println("Frames: $frames, first full picture after ${firstFullAt - started} ms, ${client.bytesIn / 1024} KB received")
        val opaque = IntArray(fb.pixels.size) { fb.pixels[it] or (0xFF shl 24) }
        val img = Bitmap.createBitmap(opaque, fb.width, fb.height, Bitmap.Config.ARGB_8888)
        val out = File(File("build/screens").apply { mkdirs() }, "live.png")
        out.outputStream().use { img.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("Saved ${out.absolutePath}")
        check(frames > 0) { "No pictures arrived" }
    }
}
