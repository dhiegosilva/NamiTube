package io.github.dhiegosilva.namitube

import io.github.dhiegosilva.namitube.player.BufferGuard
import io.github.dhiegosilva.namitube.player.Rung
import org.junit.Assert.*
import org.junit.Test

class BufferGuardTest {
    private val rungs = listOf(Rung(720, 2_500_000), Rung(480, 1_200_000), Rung(360, 700_000), Rung(144, 100_000))
    private val none = Int.MAX_VALUE

    /** One tick a second; returns the first new limit and the second it came at. */
    private fun run(g: BufferGuard, from: Int, seconds: Int, limit: Int, height: Int, bps: Long, loading: Boolean = true, buffered: (Int) -> Long): Pair<Int, Int>? {
        for (s in from until from + seconds) g.tick(s * 1000L, buffered(s - from), loading, height, limit, rungs, bps)?.let { return it to s }
        return null
    }

    @Test fun goesDownWhileThereIsStillSomethingToPlay() {
        val (limit, at) = run(BufferGuard(15), 0, 30, none, 720, 1_000_000) { 14_000L - it * 1000 }!!
        assertEquals(360, limit)                    // the highest that fits 70 % of 1 Mbit/s
        assertTrue(at in 6..11)                     // with several seconds still buffered
    }
    @Test fun fillingOrIdleBuffersAreLeftAlone() {
        assertNull(run(BufferGuard(15), 0, 30, none, 720, 1_000_000) { 500L + it * 800 })                    // the start of a video
        assertNull(run(BufferGuard(15), 0, 30, none, 720, 1_000_000, loading = false) { 30_000L - it * 1000 })  // a full buffer playing out
    }
    @Test fun comesBackUpWhenTheNetworkRecovers() {
        val g = BufferGuard(15)
        val (limit, at) = run(g, 0, 60, 360, 360, 5_000_000) { 30_000L }!!
        assertEquals(480, limit); assertEquals(20, at)
        assertEquals(none to 40, run(g, at + 1, 60, 480, 480, 5_000_000) { 30_000L })   // the top: the limit is gone
    }
    @Test fun waitsLongerAfterGoingUpTooSoon() {
        val g = BufferGuard(15)
        assertEquals(480 to 20, run(g, 0, 60, 360, 360, 5_000_000) { 30_000L })
        assertEquals(360, run(g, 21, 30, 480, 480, 1_000_000) { 9_000L - it * 1000 }!!.first)
        val again = run(g, 60, 120, 360, 360, 5_000_000) { 30_000L }!!
        assertEquals(100, again.second)             // 40 s instead of 20
    }
    @Test fun nothingBelowTheLowest() {
        assertNull(run(BufferGuard(15), 0, 30, 144, 144, 50_000) { 6_000L - it * 200 })
    }
}
