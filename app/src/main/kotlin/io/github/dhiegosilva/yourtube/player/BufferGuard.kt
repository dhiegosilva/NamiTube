package io.github.dhiegosilva.yourtube.player

/** One resolution the player can switch to: height and bit rate (bit/s, 0 = unknown). */
data class Rung(val height: Int, val bitrate: Int)

/**
 * Watches how full the buffer is and goes down a resolution while there is still something to play, then back up once the network
 * has been good for a while. A limit that had to be lowered again soon after being raised waits twice as long the next time.
 * [minSec] is the buffer preset's minimum: low = half of it (at most 8 s), healthy = 80 % of it.
 */
class BufferGuard(minSec: Int) {
    private val lowMs = minOf(8_000L, minSec * 500L)
    private val healthyMs = minSec * 800L
    private val history = ArrayDeque<Pair<Long, Long>>()   // time -> buffered, only while loading
    private var changedAt = -1L
    private var raisedAt = -1L
    private var calmSince = -1L
    private var patience = FIRST_PATIENCE

    fun reset() { history.clear(); changedAt = -1; raisedAt = -1; calmSince = -1; patience = FIRST_PATIENCE }

    /**
     * Called about once a second while playing. [limit] = the current slow-network limit (Int.MAX_VALUE = none), [height] = what is
     * being loaded, [rungs] = the resolutions on offer, [bps] = measured network speed (0 = unknown). Returns the new limit, or
     * null to leave it.
     */
    fun tick(now: Long, buffered: Long, loading: Boolean, height: Int, limit: Int, rungs: List<Rung>, bps: Long): Int? {
        // a full buffer that drains while nothing is loading is normal
        if (!loading) history.clear() else history.addLast(now to buffered)
        while (history.size > 1 && now - history.first().first > 4_000) history.removeFirst()
        val draining = history.size > 2 && buffered < history.first().second - 700

        if (buffered < healthyMs) calmSince = -1 else if (calmSince < 0) calmSince = now
        if (buffered < lowMs && draining && (changedAt < 0 || now - changedAt >= 5_000)) return lower(now, height, rungs, bps)

        if (limit == Int.MAX_VALUE || calmSince < 0 || now - maxOf(calmSince, changedAt) < patience) return null
        val next = rungs.filter { it.height > limit }.minByOrNull { it.height } ?: return Int.MAX_VALUE
        // a speed measured on small segments reads low: after three times the wait it is tried anyway
        if (bps in 1 until next.bitrate && now - maxOf(calmSince, changedAt) < patience * 3) return null
        changedAt = now; raisedAt = now
        return if (rungs.none { it.height > next.height }) Int.MAX_VALUE else next.height
    }

    /** The next limit down: the highest resolution the network carries with room to spare, at least one step lower; null at the bottom. */
    fun lower(now: Long, height: Int, rungs: List<Rung>, bps: Long): Int? {
        val below = rungs.filter { it.height < height }.sortedByDescending { it.height }
        val target = below.firstOrNull { bps > 0 && it.bitrate <= bps * 7 / 10 } ?: below.firstOrNull { bps <= 0 } ?: below.lastOrNull() ?: return null
        if (raisedAt >= 0 && now - raisedAt < 60_000) patience = minOf(patience * 2, 300_000L)
        changedAt = now; history.clear()
        return target.height
    }

    private companion object { const val FIRST_PATIENCE = 20_000L }
}
