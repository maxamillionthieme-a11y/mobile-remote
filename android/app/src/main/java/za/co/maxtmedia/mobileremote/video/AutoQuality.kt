package za.co.maxtmedia.mobileremote.video

/**
 * Picks how much video to ask for, so it stays smooth on a weak connection and gets sharper on a strong one.
 *
 * The recorder sends frames at a steady pace. When the network can't keep up they queue on the way, so they
 * arrive later and later compared with the time stamped on them, until the recorder has to skip some. That delay
 * is the sign to ask for less.
 * When frames have been on time for a while, it tries asking for more. Every change restarts the video, which
 * holds the picture still for about a second, so it drops straight to what fits and doesn't climb needlessly.
 *
 * Plain Kotlin with no Android parts, so it can be tested on the computer. Used from one thread at a time.
 */
class AutoQuality {
    data class Level(val kbps: Int, val fps: Int, val size: Double)

    private var now = START
    val level: Level get() = LEVELS[now]

    private var began = -1L       // when the first frame of this video came
    private var best = 0.0        // the smallest delay seen: what it is with nothing queued
    private var secondStart = 0L  // the second being measured
    private var bytes = 0L
    private var frames = 0
    private var fps = 0
    private var delay = 0L        // the smallest delay in this second, so one late frame doesn't count
    private var lateSeconds = 0
    private var lateBytes = 0L
    private var lateMs = 0L
    private var calmSince = 0L
    private var busiest = 0       // the most kbit/s used since then
    private var climbed = false   // this level was reached by asking for more
    private var patience = CLIMB_MS

    /** A new video is starting, with [fps] frames a second. */
    fun started(fps: Int) { began = -1L; this.fps = fps }

    /** One frame came in at [nowMs], stamped [stampMs]. True when the video should start again at the new [level]. */
    fun onFrame(nowMs: Long, stampMs: Long, size: Int): Boolean {
        val d = nowMs - stampMs
        if (began < 0) {
            began = nowMs; best = d.toDouble()
            calmSince = nowMs; busiest = 0; lateSeconds = 0
            newSecond(nowMs)
        }
        best = minOf(best, d.toDouble())
        bytes += size
        frames++
        delay = minOf(delay, d)
        val took = nowMs - secondStart
        if (took < 1000) return false

        // Skipped frames only count when the rest are late too: otherwise it's the computer that is busy.
        val skipped = frames * 1000L < took * fps * 85 / 100
        val late = delay - best > if (skipped) LATE_AND_SKIPPED_MS else LATE_MS
        val kbps = (bytes * 8 / took).toInt()
        if (late) { lateSeconds++; lateBytes += bytes; lateMs += took } else { lateSeconds = 0; lateBytes = 0; lateMs = 0 }
        best += took / 1000.0 // the two clocks drift apart a little; don't mistake that for a slow network
        newSecond(nowMs)
        if (late) {
            calmSince = nowMs; busiest = 0
            // While frames queue, what comes in is all the network can carry.
            return lateSeconds >= 2 && drop((lateBytes * 8 / lateMs).toInt(), nowMs)
        }
        busiest = maxOf(busiest, kbps)
        if (climbed && nowMs - began > SETTLED_MS) { climbed = false; patience = CLIMB_MS }
        // A still picture is already sharp at START, and says nothing about how much more the network can take.
        val useful = now < START || busiest >= level.kbps / 2
        if (now < LEVELS.lastIndex && useful && nowMs - calmSince >= patience) {
            now++
            climbed = true
            return true
        }
        return false
    }

    /** The connection broke while playing: ask for less next time. */
    fun lost(nowMs: Long) { if (began >= 0) drop(Int.MAX_VALUE, nowMs) }

    /** Goes down to the best level that fits in [kbps], with room to spare. False when already at the bottom. */
    private fun drop(kbps: Int, nowMs: Long): Boolean {
        if (now == 0) return false
        // Climbed too far? Wait longer before trying again.
        if (climbed && nowMs - began < SETTLED_MS) patience = minOf(patience * 2, MAX_PATIENCE_MS)
        climbed = false
        val fits = LEVELS.indexOfLast { it.kbps <= kbps * 0.8 }
        now = fits.coerceIn(0, now - 1)
        return true
    }

    private fun newSecond(nowMs: Long) { secondStart = nowMs; bytes = 0; frames = 0; delay = Long.MAX_VALUE }

    companion object {
        val LEVELS = listOf(
            Level(1_000, 30, 0.5),
            Level(3_000, 30, 1.0),
            Level(6_000, 60, 1.0),
            Level(12_000, 60, 1.0),
            Level(25_000, 60, 1.0),
        )
        private const val START = 2
        private const val LATE_MS = 150
        private const val LATE_AND_SKIPPED_MS = 30
        private const val CLIMB_MS = 10_000L
        private const val MAX_PATIENCE_MS = 160_000L
        private const val SETTLED_MS = 30_000L
    }
}
