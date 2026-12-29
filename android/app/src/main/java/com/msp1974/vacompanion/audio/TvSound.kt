package com.msp1974.vacompanion.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin

/**
 * The last few seconds of what the TV sounds, at 16 kHz mono, as the box next to it sends it
 * ([TvSoundReceiver]), read at the pace of this device's microphone.
 *
 * Nothing says when each sample was heard, only when its packet arrived: that is late by whatever the Wi-Fi
 * took, but the quickest packets are all late by about the same, and [EchoDelayFinder] finds that much. What
 * has to be right is the pace. The clocks of the TV and of the microphone differ in some parts per million,
 * and [EchoFilter] can't follow an echo that keeps moving away.
 *
 * Written from one thread and read from another.
 */
class TvSound(private val log: (String) -> Unit = {}) {

    private val ring = FloatArray(CAPACITY)
    private var stream = 0
    private var end = -1L // the sample after the last one received; -1 before the first
    private var lastPacketNs = 0L

    // The quickest packet of the second under way.
    private var secondStartNs = 0L
    private var quickestLate = Long.MAX_VALUE
    private var quickestNs = 0L
    private var quickestEnd = 0L

    // Where the microphone is: the sample [micCount] was captured at [micAtNs].
    private var micCount = 0L
    private var micAtNs = 0L

    // How far ahead of the microphone's count that of the TV is, in samples, and how much that grows with each
    // sample of the microphone: a Kalman filter with both, corrected once a second.
    private var ahead = 0.0
    private var growth = 0.0
    private var aheadAt = 0L
    private var pAhead = 0.0
    private var pBoth = 0.0
    private var pGrowth = 0.0
    private var known = false
    private var strange = 0

    private var next = Double.NaN
    private var nextLead = 0f
    private var missing = 0L

    /** Whether the TV has been sounding lately, so that the microphone is worth holding back for it. */
    @Synchronized
    fun isSounding(nowNs: Long): Boolean = end >= 0 && nowNs - lastPacketNs in 0 until SOUNDING_NS

    /** What it knows of the clocks and what it has missed since the last time, for the log. */
    @Synchronized
    fun summary(): String = "clocks differ in %.1f ppm, %d ms of sound came too late".format(growth * 1e6, missing * 1000 / RATE)
        .also { missing = 0 }

    /** [count] samples of the packet, the first of which is number [first] of that [stream], arrived at [arrivedNs]. */
    @Synchronized
    fun receive(stream: Int, first: Long, count: Int, arrivedNs: Long, sample: (Int) -> Float) {
        if (first < 0 || count <= 0 || count > CAPACITY / 4) return
        if (end < 0 || stream != this.stream || abs(first - end) > CAPACITY / 4) {
            // The first of all, the box has started again, or nothing has come for long.
            if (stream != this.stream) known = false
            this.stream = stream
            ring.fill(0f)
            end = first
            quickestLate = Long.MAX_VALUE
            secondStartNs = arrivedNs
        }
        for (at in end until first) ring[(at and MASK).toInt()] = 0f // lost on the way
        for (i in 0 until count) ring[((first + i) and MASK).toInt()] = sample(i)
        lastPacketNs = arrivedNs
        if (first + count > end) {
            end = first + count
            val late = arrivedNs - end * NS_PER_SAMPLE
            if (late < quickestLate) {
                quickestLate = late
                quickestNs = arrivedNs
                quickestEnd = end
            }
        }
        if (arrivedNs - secondStartNs >= SECOND_NS) {
            if (quickestLate != Long.MAX_VALUE && micCount > 0) correct()
            quickestLate = Long.MAX_VALUE
            secondStartNs = arrivedNs
        }
    }

    // The quickest packet says which sample of the TV goes with which of the microphone.
    private fun correct() {
        val mic = micCount + (quickestNs - micAtNs).toDouble() / NS_PER_SAMPLE
        val measured = quickestEnd - mic
        val at = mic.toLong()
        if (!known) {
            start(measured, at)
            return
        }
        val passed = (at - aheadAt).toDouble()
        if (passed <= 0) return
        ahead += growth * passed
        pAhead += passed * (2 * pBoth + passed * pGrowth) + AHEAD_WANDER * passed
        pBoth += passed * pGrowth
        pGrowth += GROWTH_WANDER * passed
        aheadAt = at
        val error = measured - ahead
        if (abs(error) > JUMP) {
            // Once is a second of bad Wi-Fi. If it stays there, samples were lost.
            if (++strange >= 3) {
                log("the TV's sound moved %.0f ms".format(error * 1000 / RATE))
                start(measured, at)
            }
            return
        }
        strange = 0
        val total = pAhead + NOISE * NOISE
        val kAhead = pAhead / total
        val kGrowth = pBoth / total
        ahead += kAhead * error
        growth += kGrowth * error
        pGrowth -= kGrowth * pBoth
        pBoth -= kAhead * pBoth
        pAhead -= kAhead * pAhead
    }

    private fun start(measured: Double, at: Long) {
        ahead = measured
        aheadAt = at
        pAhead = NOISE * NOISE
        pBoth = 0.0
        // What was learned of the clocks is still true.
        if (pGrowth == 0.0) pGrowth = LIKELY_GROWTH * LIKELY_GROWTH
        known = true
        strange = 0
        next = Double.NaN
    }

    /**
     * Adds to [out] what the TV sounds [leadMs] after the moment [atNs] at which the microphone captured the first
     * of as many samples. To be called for all that the microphone captures, in order: it counts them.
     */
    @Synchronized
    fun addTo(out: FloatArray, atNs: Long, leadMs: Float) {
        val at = micCount
        micCount += out.size
        micAtNs = atNs + out.size * NS_PER_SAMPLE
        if (!known || end < 0) return
        if (atNs - lastPacketNs > SECOND_NS) {
            // The TV is quiet, or off.
            next = Double.NaN
            return
        }
        val wanted = at + ahead + growth * (at - aheadAt) + leadMs * RATE / 1000
        // Followed little by little: a jump, however small, is an echo that moves.
        if (next.isNaN() || leadMs != nextLead || abs(wanted - next) > JUMP) next = wanted
        nextLead = leadMs
        val step = 1 + growth + (wanted - next) / CATCH_UP
        for (i in out.indices) {
            val whole = floor(next).toLong()
            if (whole + HALF >= end) missing++
            else if (whole - HALF > end - CAPACITY && whole - HALF >= 0) {
                val taps = KERNEL[((next - whole) * PHASES).toInt()]
                var sum = 0f
                for (k in taps.indices) sum += taps[k] * ring[((whole - HALF + 1 + k) and MASK).toInt()]
                out[i] += sum
            }
            next += step
        }
    }

    companion object {
        private const val RATE = 16000
        private const val NS_PER_SAMPLE = 1_000_000_000L / RATE
        private const val SECOND_NS = 1_000_000_000L
        private const val CAPACITY = 1 shl 16 // 4 s
        private const val MASK = (CAPACITY - 1).toLong()
        private const val SOUNDING_NS = 5 * SECOND_NS

        private const val NOISE = 16.0 // samples: how much the quickest packet of a second varies
        private const val LIKELY_GROWTH = 60e-6 // how much two clocks usually differ
        private const val AHEAD_WANDER = 1e-6 // per sample
        private const val GROWTH_WANDER = 1e-19 // per sample: the clocks change with the temperature, over minutes
        private const val JUMP = RATE * 30 / 1000
        private const val CATCH_UP = 5.0 * RATE

        // To read between two samples: a windowed sinc for each of [PHASES] positions between them.
        private const val HALF = 8
        private const val PHASES = 64
        private val KERNEL = Array(PHASES) { phase ->
            FloatArray(2 * HALF) { i ->
                val x = i - HALF + 1 - (phase + 0.5) / PHASES
                val sinc = sin(PI * x) / (PI * x)
                (sinc * max(0.0, 0.5 + 0.5 * cos(PI * x / HALF))).toFloat()
            }
        }
    }
}
