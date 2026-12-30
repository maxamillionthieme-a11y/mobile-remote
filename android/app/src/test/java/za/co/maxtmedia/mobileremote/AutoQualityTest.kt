package za.co.maxtmedia.mobileremote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import za.co.maxtmedia.mobileremote.video.AutoQuality
import za.co.maxtmedia.mobileremote.video.VideoClient
import kotlin.random.Random

/** Auto quality on pretend networks, in pretend time. */
class AutoQualityTest {
    private class Run(val levels: List<Pair<Double, Int>>) {
        /** The kbit/s asked for at [second]. */
        fun at(second: Int) = levels.last { it.first <= second }.second
        val changes get() = levels.size - 1
        fun changesAfter(second: Int) = levels.count { it.first > second }
    }

    /**
     * Plays [seconds] over a link that carries link(second) kbit/s. The screen needs [use] of what the level allows.
     * Up to 150 KB queues on the way; when that's full the recorder skips frames, as the real one does.
     */
    private fun play(seconds: Int, use: Double = 1.0, drift: Double = 0.0, jitter: Int = 0, link: (Int) -> Int): Run {
        val auto = AutoQuality()
        val random = Random(1)
        val levels = mutableListOf(0.0 to auto.level.kbps)
        var t = 0.0; var free = 0.0; var start = 0.0; var arrivedBefore = 0L
        auto.started(auto.level.fps)
        while (t < seconds * 1000) {
            val l = auto.level
            val rate = link((t / 1000).toInt()).toDouble() // kbit/s = bits a millisecond
            val frame = (l.kbps * use * 1000 / 8 / l.fps).toInt()
            val queued = maxOf(0.0, free - t) * rate / 8
            if (queued < 150_000) {
                free = maxOf(free, t) + frame * 8 / rate
                val arrives = maxOf(arrivedBefore, (free + 40 + random.nextInt(jitter + 1) + t * drift).toLong())
                arrivedBefore = arrives
                if (auto.onFrame(arrives, (t - start).toLong(), frame)) {
                    t = maxOf(t, free) + 1000; start = t; free = t
                    levels += t / 1000 to auto.level.kbps
                    auto.started(auto.level.fps)
                    continue
                }
            }
            t += 1000.0 / l.fps
        }
        return Run(levels)
    }

    @Test fun strongConnectionClimbsToTheTopAndStays() {
        val r = play(120) { 100_000 }
        assertEquals(25_000, r.at(40)); assertEquals(2, r.changes)
    }

    @Test fun weakConnectionDropsQuicklyToWhatFits() {
        for ((link, want) in listOf(4_500 to 3_000, 2_000 to 1_000, 600 to 1_000)) {
            val r = play(9) { link }
            assertEquals("link $link: ${r.levels}", want, r.at(8))
        }
    }

    @Test fun followsAConnectionThatChanges() {
        val r = play(200) { s -> if (s in 60..119) 4_500 else 60_000 }
        assertEquals("${r.levels}", 25_000, r.at(59))
        assertEquals("${r.levels}", 3_000, r.at(68))
        assertEquals("${r.levels}", 25_000, r.at(199))
    }

    @Test fun doesNotKeepTryingWhatDoesNotFit() {
        val r = play(600) { 9_000 }
        assertEquals(6_000, r.at(599))
        assertTrue("${r.levels}", r.changes <= 12 && r.changesAfter(300) <= 4)
    }

    @Test fun quietScreenIsLeftAlone() = assertEquals(0, play(600, use = 0.05) { 100_000 }.changes)

    @Test fun quietScreenGetsItsSharpnessBack() {
        val r = play(120, use = 0.4) { s -> if (s < 10) 500 else 50_000 }
        assertEquals("${r.levels}", 6_000, r.at(119))
    }

    @Test fun unevenArrivalsAndDriftingClocksAreNotASlowNetwork() {
        assertEquals(25_000, play(3600, drift = 0.0002, jitter = 120) { 100_000 }.at(3599))
        assertEquals(2, play(3600, drift = 0.0002, jitter = 120) { 100_000 }.changes)
    }

    @Test fun aBrokenConnectionAsksForLessButAFailedStartDoesNot() {
        val a = AutoQuality()
        a.started(60); a.lost(0); assertEquals(6_000, a.level.kbps)
        a.onFrame(0, 0, 1000); a.lost(500); assertEquals(3_000, a.level.kbps)
    }

    @Test fun aBusyComputerThatSkipsFramesIsNotASlowNetwork() {
        val a = AutoQuality()
        a.started(60)
        for (i in 0 until 2000) assertTrue(!a.onFrame(i * 40L + 20 + i % 5, i * 40L, 2000)) // 25 a second, on time
    }

    /** Against a real helper on a slowed-down link: MR_AUTO_HOST, _PORT, _PASS, _SECS. */
    @Test fun liveHelper() {
        val host = System.getenv("MR_AUTO_HOST")
        assumeTrue("MR_AUTO_HOST not set", !host.isNullOrEmpty())
        val auto = AutoQuality()
        val t0 = System.nanoTime() / 1_000_000
        val end = t0 + System.getenv("MR_AUTO_SECS").toLong() * 1000
        fun now() = System.nanoTime() / 1_000_000
        var last = 0L; var worst = 0L; var n = 0; var tick = t0
        while (now() < end) {
            val l = auto.level
            println("AUTO %.1fs asking for %d kbit/s".format((now() - t0) / 1000.0, l.kbps))
            lateinit var v: VideoClient
            var again = false; var first = Long.MAX_VALUE
            v = VideoClient(host, System.getenv("MR_AUTO_PORT").toInt(), System.getenv("MR_AUTO_PASS"),
                VideoClient.Want(l.fps, l.kbps, (2560 * l.size).toInt(), (1440 * l.size).toInt()),
                object : VideoClient.Listener {
                    override fun onSetup(sps: ByteArray, pps: ByteArray) {}
                    override fun onFrame(data: ByteArray, key: Boolean, timeUs: Long) {
                        if (again) return
                        val t = now(); val d = t - timeUs / 1000
                        first = minOf(first, d); worst = maxOf(worst, d - first); n++
                        if (last != 0L && t - last > 500) println("AUTO %.1fs picture stood still %d ms".format((t - t0) / 1000.0, t - last))
                        last = t
                        if (t - tick >= 5000) { println("AUTO %.1fs %d frames/s, worst delay %d ms".format((t - t0) / 1000.0, n * 1000 / (t - tick), worst)); tick = t; n = 0; worst = 0 }
                        if (auto.onFrame(t, timeUs / 1000, data.size)) { again = true; v.close() }
                        if (t > end) v.close()
                    }
                })
            auto.started(l.fps)
            try { v.connect(); v.run() } catch (e: java.io.IOException) { println("AUTO lost: $e"); auto.lost(now()); Thread.sleep(1000) }
            v.close()
        }
        println("AUTO end at ${auto.level.kbps}")
    }
}
