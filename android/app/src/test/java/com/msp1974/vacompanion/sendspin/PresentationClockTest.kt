package com.msp1974.vacompanion.sendspin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

class PresentationClockTest {
    private val rate = 48000
    private val clock = PresentationClock(rate)

    /** Plays from [from] to [to] seconds, asking every 10 ms, and gives how far each answer is from the truth (ms). */
    private fun play(from: Int, to: Int, swing: (Double) -> Double): List<Double> = (from * 100 until to * 100).map { i ->
        val seconds = i / 100.0
        val truth = START + (seconds * 1e6).toLong()
        (clock.steady((seconds * rate).toLong(), truth + (swing(seconds) * 1000).toLong()) - truth) / 1000.0
    }

    /** What sendspin-cpp does: it follows 0.2 ms per second, and cuts when it is more than 5 ms away. */
    private fun cuts(errors: List<Double>): Int {
        var followed = errors.first()
        var cuts = 0
        for (error in errors) {
            followed += (error - followed).coerceIn(-0.002, 0.002)
            if (abs(error - followed) > 5) {
                cuts++
                followed = error
            }
        }
        return cuts
    }

    private val bluetooth = { s: Double -> 8 * sin(2 * Math.PI * s / 4.4) }

    @Test
    fun theSwingOfBluetoothDoesNotCutTheSound() {
        assertTrue("the test does not show the fault", cuts((0 until 6000).map { bluetooth(it / 100.0) }) > 20)
        val steady = play(0, 60, bluetooth)
        assertEquals(0, cuts(steady))
        assertTrue(steady.takeLast(1000).all { abs(it) < 2 })
    }

    @Test
    fun aSwingThatStartsAtItsFurthestDoesNotEither() {
        assertEquals(0, cuts(play(0, 120) { s -> 8 * sin(2 * Math.PI * (s + 1.1) / 4.4) }))
    }

    @Test
    fun aStrayTimestampIsLeftOut() {
        val errors = play(0, 20) { s -> if (s in 10.0..10.5) -120.0 else 0.0 }
        assertTrue(errors.all { abs(it) < 0.1 })
    }

    @Test
    fun aRealStopIsFollowed() {
        val errors = play(0, 20) { s -> if (s >= 10) 300.0 else 0.0 }
        assertEquals(300.0, errors.last(), 0.1)
        assertEquals(1, cuts(errors))
    }

    @Test
    fun aClockThatRunsSlightlyFastIsFollowed() {
        val errors = play(0, 600) { s -> s * 0.05 }
        assertEquals(30.0, errors.last(), 1.0)
        assertEquals(0, cuts(errors))
    }

    companion object {
        private const val START = 5_000_000_000L
    }
}
