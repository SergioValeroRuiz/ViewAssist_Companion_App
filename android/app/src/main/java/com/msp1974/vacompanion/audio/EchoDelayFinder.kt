package com.msp1974.vacompanion.audio

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Measures how long after the reference its echo reaches the microphone, by comparing the two every
 * couple of seconds (generalised cross-correlation with phase transform).
 *
 * Android says when each sample is played, but not every device tells the truth, and over Bluetooth
 * few do. [EchoFilter] only looks a quarter of a second back, so a larger error has to be found first.
 */
class EchoDelayFinder {

    private val fft = Fft(SIZE)
    private val mic = FloatArray(SIZE)
    private val played = FloatArray(SIZE)
    private val re = FloatArray(SIZE)
    private val im = FloatArray(SIZE)
    private val crossRe = FloatArray(SIZE)
    private val crossIm = FloatArray(SIZE)
    private var count = 0
    private var previousMs: Float? = null

    fun reset() {
        count = 0
        previousMs = null
        crossRe.fill(0f)
        crossIm.fill(0f)
    }

    /**
     * Adds a block of both signals (16 kHz, an even [length]). Returns the delay in ms, negative if the
     * echo comes first, once two measurements in a row agree; otherwise null.
     */
    fun add(micBlock: FloatArray, offset: Int, playedBlock: FloatArray, length: Int): Float? {
        for (i in 0 until length step 2) {
            mic[count] = micBlock[offset + i] + micBlock[offset + i + 1]
            played[count] = playedBlock[i] + playedBlock[i + 1]
            if (++count == SIZE) {
                count = 0
                val found = measure()
                val before = previousMs
                previousMs = found
                if (found != null && before != null && abs(found - before) <= AGREE_MS) return found
            }
        }
        return null
    }

    private fun measure(): Float? {
        // Both real, so one transform does for the two.
        var energy = 0f
        for (i in 0 until SIZE) {
            re[i] = mic[i]
            im[i] = played[i]
            energy += played[i] * played[i]
        }
        if (energy < MIN_ENERGY) return null
        fft.forward(re, im)
        for (k in 0..SIZE / 2) {
            val m = (SIZE - k) % SIZE
            val mr = 0.5f * (re[k] + re[m]); val mi = 0.5f * (im[k] - im[m])
            val pr = 0.5f * (im[k] + im[m]); val pi = 0.5f * (re[m] - re[k])
            // Averaged over measurements: what is played is always there, voices and noise are not.
            crossRe[k] = MEMORY * crossRe[k] + mr * pr + mi * pi
            crossIm[k] = MEMORY * crossIm[k] + mi * pr - mr * pi
        }
        re.fill(0f)
        im.fill(0f)
        for (k in LOWEST_BIN until SIZE / 2) {
            val size = sqrt(crossRe[k] * crossRe[k] + crossIm[k] * crossIm[k])
            if (size <= 0f) continue
            re[k] = crossRe[k] / size
            im[k] = crossIm[k] / size
            re[SIZE - k] = re[k]
            im[SIZE - k] = -im[k]
        }
        fft.inverse(re, im)
        var best = 0
        var bestValue = 0f
        var sum = 0.0
        for (lag in -EARLIEST..LATEST) {
            val value = abs(re[(lag + SIZE) % SIZE])
            sum += value * value
            if (value > bestValue) {
                bestValue = value
                best = lag
            }
        }
        val typical = sqrt(sum / (EARLIEST + LATEST + 1)).toFloat()
        return if (bestValue >= CLEAR_PEAK * max(typical, 1e-9f)) best * 1000f / RATE else null
    }

    companion object {
        private const val RATE = 8000
        private const val SIZE = 16384 // 2 s
        private const val EARLIEST = RATE * 200 / 1000
        private const val LATEST = RATE * 700 / 1000
        private const val LOWEST_BIN = 200 * SIZE / RATE // 200 Hz: small speakers play nothing below
        private const val MEMORY = 0.5f
        private const val CLEAR_PEAK = 10f
        private const val AGREE_MS = 2f
        private const val MIN_ENERGY = 1e-2f
    }
}
