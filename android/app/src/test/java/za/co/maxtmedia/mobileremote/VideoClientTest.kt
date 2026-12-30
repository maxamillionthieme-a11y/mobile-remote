package za.co.maxtmedia.mobileremote

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import za.co.maxtmedia.mobileremote.video.VideoClient
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/** The phone's side of linux/video/PROTOCOL.md, against a pretend helper playing a small real clip. */
class VideoClientTest {
    private val want = VideoClient.Want(60, 10_000, 2560, 1440)
    private val clip = javaClass.classLoader!!.getResourceAsStream("video.flv")!!.use { it.readBytes() }

    private class Seen : VideoClient.Listener {
        var sps = ByteArray(0); var pps = ByteArray(0)
        val frames = mutableListOf<ByteArray>(); val keys = mutableListOf<Boolean>(); val times = mutableListOf<Long>()
        override fun onSetup(sps: ByteArray, pps: ByteArray) { this.sps = sps; this.pps = pps }
        override fun onFrame(data: ByteArray, key: Boolean, timeUs: Long) { frames += data; keys += key; times += timeUs }
    }

    /** Runs a client against a helper that sends [video]; returns what the client saw and how it ended. */
    private fun play(video: ByteArray, password: String = "secret", chunk: Int = 1000): Pair<Seen, IOException?> {
        val seen = Seen()
        var end: IOException? = null
        val helperError = AtomicReference<Throwable>()
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val helper = thread {
                try {
                    server.accept().use { s ->
                        val hello = "MRV1".toByteArray() + ByteArray(16) { it.toByte() }
                        s.getOutputStream().write(hello)
                        val login = ByteArray(41).also { DataInputStream(s.getInputStream()).readFully(it) }
                        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec("secret".toByteArray(), "HmacSHA256")) }
                        if (!mac.doFinal(hello).contentEquals(login.copyOf(32))) { s.getOutputStream().write(1); return@use }
                        val asked = ByteBuffer.wrap(login, 32, 9)
                        assertEquals(want, VideoClient.Want(asked.get().toInt(), asked.int, asked.short.toInt(), asked.short.toInt()))
                        s.getOutputStream().write(0)
                        video.toList().chunked(chunk).forEach { s.getOutputStream().write(it.toByteArray()) }
                    }
                } catch (t: Throwable) { helperError.set(t) }
            }
            val client = VideoClient("127.0.0.1", server.localPort, password, want, seen)
            try { client.connect(); client.run() } catch (e: IOException) { end = e } finally { client.close() }
            helper.join(5000)
        }
        helperError.get()?.let { throw it }
        return seen to end
    }

    /** The kinds of H.264 parts in a frame, checking each has a start code. */
    private fun kinds(data: ByteArray): List<Int> = buildList {
        for (i in 0..data.size - 5) {
            if (data[i] == 0.toByte() && data[i + 1] == 0.toByte() && data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte()) {
                add(data[i + 4].toInt() and 31)
            }
        }
    }

    @Test fun readsARealClip() {
        for (chunk in listOf(7, 1000)) { // tiny pieces too: the network can cut anywhere
            val (seen, _) = play(clip, chunk = chunk)
            assertEquals(listOf(7), kinds(seen.sps))
            assertEquals(listOf(8), kinds(seen.pps))
            assertEquals(12, seen.frames.size)
            assertEquals(listOf(0, 6), seen.keys.indices.filter { seen.keys[it] })
            seen.frames.forEachIndexed { i, f -> assertTrue("frame $i", (if (seen.keys[i]) 5 else 1) in kinds(f)) }
            assertEquals((0L..11L).map { it * 100_000 }, seen.times)
        }
    }

    @Test fun wrongPasswordIsRefused() {
        val (seen, end) = play(clip, password = "wrong")
        assertTrue("$end", end is VideoClient.Refused)
        assertEquals(0, seen.frames.size)
    }

    @Test fun brokenDataEndsCleanly() {
        val junk = clip.copyOf().also { for (i in 400 until 600) it[i] = 0x7F }
        assertTrue(play(junk).second is IOException)
        assertTrue(play(clip.copyOf(clip.size / 2)).second is IOException)
        assertTrue(play("GET / HTTP/1.1".toByteArray()).second is IOException)
    }

    @Test fun lengthsBecomeStartCodes() {
        val body = byteArrayOf(9, 9, 0, 0, 0, 2, 0x65, 1, 0, 0, 0, 1, 0x41)
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 0x65, 1, 0, 0, 0, 1, 0x41), VideoClient.withStartCodes(body, 2, 4))
        assertThrows(IOException::class.java) { VideoClient.withStartCodes(byteArrayOf(0, 0, 0, 9, 1), 0, 4) }
    }

    /** Against a real helper: MR_VIDEO_HOST, MR_VIDEO_PORT and MR_VIDEO_PASS. Saves build/live.h264. */
    @Test fun liveHelper() {
        val host = System.getenv("MR_VIDEO_HOST")
        assumeTrue("MR_VIDEO_HOST not set", !host.isNullOrEmpty())
        val seen = Seen()
        val client = VideoClient(host, System.getenv("MR_VIDEO_PORT").toInt(), System.getenv("MR_VIDEO_PASS"), want, seen)
        client.connect()
        thread { Thread.sleep(4000); client.close() }
        client.run()
        println("LIVE ${seen.frames.size} frames, ${client.bytesIn / 1024} KB")
        File("build/live.h264").outputStream().use { o -> o.write(seen.sps); o.write(seen.pps); seen.frames.forEach(o::write) }
        assertTrue(seen.frames.size > 60)
    }
}
