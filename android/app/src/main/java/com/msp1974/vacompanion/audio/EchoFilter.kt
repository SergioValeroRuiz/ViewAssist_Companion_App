package com.msp1974.vacompanion.audio

/**
 * Learns how the speaker's sound reaches the microphone and subtracts it: a partitioned
 * frequency-domain Kalman filter (Enzner & Vary, 2006).
 *
 * It only ever subtracts a filtered copy of what is being played, so whatever else the microphone
 * hears passes through untouched. That is what a wake word needs. WebRTC's echo canceller (in the
 * `webrtc-apm` module) also mutes the microphone whenever it suspects echo is left, which is right for
 * a call but silences somebody talking over music.
 *
 * Works on blocks of [BLOCK] samples at 16 kHz, in floats of -1..1. Not thread safe.
 */
class EchoFilter(private val partitions: Int = 16) {

    private val fft = Fft(SIZE)
    private val bins = BLOCK + 1

    // Per partition: spectrum of the played sound (a ring, newest at `newest`), the learned filter, and
    // how unsure of it we are.
    private val xRe = Array(partitions) { FloatArray(bins) }
    private val xIm = Array(partitions) { FloatArray(bins) }
    private val hRe = Array(partitions) { FloatArray(bins) }
    private val hIm = Array(partitions) { FloatArray(bins) }
    private val doubt = Array(partitions) { FloatArray(bins) }
    private var newest = 0

    private val lastPlayed = FloatArray(BLOCK)
    private val noise = FloatArray(bins)
    private val gain = FloatArray(bins)
    private val eRe = FloatArray(bins)
    private val eIm = FloatArray(bins)
    private val re = FloatArray(SIZE)
    private val im = FloatArray(SIZE)

    // Blocks since anything was played: past the filter's length there is no echo left to remove.
    private var quietBlocks = partitions + 1
    private var micEnergy = 0f
    private var outEnergy = 0f
    private var mix = 0f

    /** How much of the microphone's energy is being removed lately, in dB (0 when nothing is). */
    val reductionDb: Float
        get() = if (mix <= 0f || outEnergy <= 0f || micEnergy <= outEnergy) 0f
        else (10 * kotlin.math.log10(micEnergy / outEnergy))

    init { reset() }

    /** Forgets everything learned. */
    fun reset() {
        for (p in 0 until partitions) {
            xRe[p].fill(0f); xIm[p].fill(0f); hRe[p].fill(0f); hIm[p].fill(0f)
            doubt[p].fill(1f)
        }
        lastPlayed.fill(0f)
        noise.fill(0f)
        quietBlocks = partitions + 1
        micEnergy = 0f
        outEnergy = 0f
        mix = 0f
    }

    /** Removes the echo of [played] from the block of [mic] at [offset], in place. */
    fun process(mic: FloatArray, offset: Int, played: FloatArray) {
        quietBlocks = if (played.all { it == 0f }) quietBlocks + 1 else 0
        // Nothing playing, and its tail has gone: leave the microphone alone and keep what was learned.
        if (quietBlocks > partitions) {
            mix = 0f
            return
        }

        // Spectrum of the last two blocks played.
        newest = (newest + partitions - 1) % partitions
        System.arraycopy(lastPlayed, 0, re, 0, BLOCK)
        System.arraycopy(played, 0, re, BLOCK, BLOCK)
        System.arraycopy(played, 0, lastPlayed, 0, BLOCK)
        im.fill(0f)
        fft.forward(re, im)
        System.arraycopy(re, 0, xRe[newest], 0, bins)
        System.arraycopy(im, 0, xIm[newest], 0, bins)

        // The echo expected from it.
        re.fill(0f)
        im.fill(0f)
        for (p in 0 until partitions) {
            val a = xRe[(newest + p) % partitions]
            val b = xIm[(newest + p) % partitions]
            val c = hRe[p]
            val d = hIm[p]
            for (k in 0 until bins) {
                re[k] += a[k] * c[k] - b[k] * d[k]
                im[k] += a[k] * d[k] + b[k] * c[k]
            }
        }
        for (k in 1 until BLOCK) {
            re[SIZE - k] = re[k]
            im[SIZE - k] = -im[k]
        }
        fft.inverse(re, im)

        // What is left once it is taken away. re[BLOCK..] holds the echo, and is turned into the residual.
        var micSum = 0f
        var outSum = 0f
        for (i in 0 until BLOCK) {
            val m = mic[offset + i]
            val e = m - re[BLOCK + i]
            re[BLOCK + i] = e
            re[i] = 0f
            micSum += m * m
            outSum += e * e
        }

        // While it is still learning the filter can add more than it removes: use the microphone as it is
        // then. Faded over a block, so that changing over doesn't click.
        micEnergy = ENERGY_MEMORY * micEnergy + (1 - ENERGY_MEMORY) * micSum
        outEnergy = ENERGY_MEMORY * outEnergy + (1 - ENERGY_MEMORY) * outSum
        val target = if (outEnergy < micEnergy) 1f else 0f
        val step = (target - mix) / BLOCK
        for (i in 0 until BLOCK) {
            mix += step
            mic[offset + i] += mix * (re[BLOCK + i] - mic[offset + i])
        }
        mix = target

        learn()
    }

    // Corrects the filter with the residual in re[BLOCK..] (re[..BLOCK] is zero).
    private fun learn() {
        im.fill(0f)
        fft.forward(re, im)
        System.arraycopy(re, 0, eRe, 0, bins)
        System.arraycopy(im, 0, eIm, 0, bins)
        for (k in 0 until bins) {
            noise[k] = NOISE_MEMORY * noise[k] + (1 - NOISE_MEMORY) * (eRe[k] * eRe[k] + eIm[k] * eIm[k])
            gain[k] = noise[k] + FLOOR
        }
        for (p in 0 until partitions) {
            val a = xRe[(newest + p) % partitions]
            val b = xIm[(newest + p) % partitions]
            val u = doubt[p]
            for (k in 0 until bins) gain[k] += 0.5f * u[k] * (a[k] * a[k] + b[k] * b[k])
        }
        for (p in 0 until partitions step 2) learnPair(p, if (p + 1 < partitions) p + 1 else -1)
    }

    // The correction of each partition has to be cut to half its length in time, which takes a transform
    // there and back. Both being real, two partitions share one: the first as the real part, the second
    // as the imaginary one.
    private fun learnPair(p: Int, q: Int) {
        re.fill(0f)
        im.fill(0f)
        addCorrection(p, imaginary = false)
        if (q >= 0) addCorrection(q, imaginary = true)
        fft.inverse(re, im)
        java.util.Arrays.fill(re, BLOCK, SIZE, 0f)
        java.util.Arrays.fill(im, BLOCK, SIZE, 0f)
        fft.forward(re, im)
        for (k in 0 until bins) {
            val m = (SIZE - k) % SIZE
            hRe[p][k] = KEEP * (hRe[p][k] + 0.5f * (re[k] + re[m]))
            hIm[p][k] = KEEP * (hIm[p][k] + 0.5f * (im[k] - im[m]))
            if (q >= 0) {
                hRe[q][k] = KEEP * (hRe[q][k] + 0.5f * (im[k] + im[m]))
                hIm[q][k] = KEEP * (hIm[q][k] + 0.5f * (re[m] - re[k]))
            }
        }
        updateDoubt(p)
        if (q >= 0) updateDoubt(q)
    }

    private fun addCorrection(p: Int, imaginary: Boolean) {
        val a = xRe[(newest + p) % partitions]
        val b = xIm[(newest + p) % partitions]
        val u = doubt[p]
        for (k in 0 until bins) {
            val g = u[k] / gain[k]
            // gain * conj(played) * residual
            val r = g * (a[k] * eRe[k] + b[k] * eIm[k])
            val i = g * (a[k] * eIm[k] - b[k] * eRe[k])
            val m = (SIZE - k) % SIZE
            if (!imaginary) {
                re[k] += r; im[k] += i
                if (m != k) { re[m] += r; im[m] -= i }
            } else {
                re[k] -= i; im[k] += r
                if (m != k) { re[m] += i; im[m] += r }
            }
        }
    }

    private fun updateDoubt(p: Int) {
        val a = xRe[(newest + p) % partitions]
        val b = xIm[(newest + p) % partitions]
        val u = doubt[p]
        for (k in 0 until bins) {
            val seen = 0.5f * u[k] * (a[k] * a[k] + b[k] * b[k]) / gain[k]
            u[k] = KEEP * KEEP * (1 - seen) * u[k] +
                (1 - KEEP * KEEP) * (hRe[p][k] * hRe[p][k] + hIm[p][k] * hIm[p][k])
        }
    }

    companion object {
        /** Samples per block: 16 ms at 16 kHz, a fifth of a microphone read. */
        const val BLOCK = 256
        private const val SIZE = 2 * BLOCK

        // How steady the path from speaker to microphone is taken to be, per block. Lower follows changes
        // sooner but removes less.
        private const val KEEP = 0.999f
        private const val NOISE_MEMORY = 0.5f
        private const val ENERGY_MEMORY = 0.9f
        private const val FLOOR = 1e-7f
    }
}
