package com.msp1974.vacompanion.sendspin

import kotlin.math.abs

/**
 * When each frame is heard, without the swing that Bluetooth adds to it.
 *
 * Android's timestamps for a Bluetooth output swing by several milliseconds every few seconds, although
 * the sound itself is steady. sendspin-cpp takes that for a loss of sync: past 5 ms it throws away
 * a whole chunk (some 95 ms) and fills the hole with silence, which is heard as a cut.
 *
 * A steady sound only has one unknown: the moment at which frame 0 would have been heard. That is what is
 * averaged here, and it moves so slowly that the library follows it one frame at a time, unheard.
 */
class PresentationClock(private val sampleRate: Int) {

    private var started = false
    private var startUs = 0.0       // the one that is given out
    private var averageUs = 0.0
    private var lastUs = 0L
    private var farSinceUs = 0L
    private var lowUs = 0.0
    private var highUs = 0.0

    /** The moment (µs) at which [frames] were heard, from the one that Android says, [atUs]. */
    fun steady(frames: Long, atUs: Long): Long {
        val playedUs = frames * 1_000_000.0 / sampleRate
        val measuredUs = atUs - playedUs
        val elapsedUs = (atUs - lastUs).coerceIn(0, AVERAGE_US)
        lastUs = maxOf(lastUs, atUs)

        when {
            !started -> restart(measuredUs)
            abs(measuredUs - startUs) > FAR_US -> {
                // A stray timestamp is left out. If it stays there, the sound did stop or jump.
                if (farSinceUs == 0L) farSinceUs = atUs
                if (atUs - farSinceUs > FAR_FOR_US) restart(measuredUs)
            }
            else -> {
                farSinceUs = 0
                averageUs += (measuredUs - averageUs) * elapsedUs / AVERAGE_US
                val most = elapsedUs * MAX_SLEW
                startUs += (averageUs - startUs).coerceIn(-most, most)
                lowUs = minOf(lowUs, measuredUs)
                highUs = maxOf(highUs, measuredUs)
            }
        }
        return (startUs + playedUs).toLong()
    }

    /** How much the timestamps have swung (µs) since the last call. */
    fun takeSwingUs(): Long {
        val swing = (highUs - lowUs).toLong()
        lowUs = averageUs
        highUs = averageUs
        return swing
    }

    private fun restart(measuredUs: Double) {
        started = true
        startUs = measuredUs
        averageUs = measuredUs
        lowUs = measuredUs
        highUs = measuredUs
        farSinceUs = 0
    }

    companion object {
        private const val AVERAGE_US = 10_000_000L
        // The library corrects one frame per chunk: some 0.2 ms per second. Below that, it never falls behind.
        private const val MAX_SLEW = 0.00015
        private const val FAR_US = 30_000
        private const val FAR_FOR_US = 1_000_000
    }
}
