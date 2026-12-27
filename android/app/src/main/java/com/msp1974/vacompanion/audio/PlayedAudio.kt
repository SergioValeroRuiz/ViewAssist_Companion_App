package com.msp1974.vacompanion.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * The last few seconds one player has sent to its AudioTrack, at 16 kHz mono, with the time each sample
 * is heard - so that it can be taken out of what the microphone picks up ([EchoCanceller]).
 *
 * The player calls [start] whenever its track starts again from frame 0, [write] with everything it
 * gives the track and [onPlayed] with the track's timestamps. Written, timed and read on different threads.
 */
class PlayedAudio {

    private val ring = FloatArray(CAPACITY)
    private var total = 0L // samples at 16 kHz ever put in the ring since start()
    private var framesWritten = 0L
    private var channels = 0
    private var rate = 0
    private var resampler: Resampler? = null

    private var heardFrame = -1L
    private var heardAtNs = 0L
    private var next = -1L

    /** The volume the player applies itself, 0..1. */
    @Volatile
    var gain = 1f

    @Synchronized
    fun start(sampleRate: Int, channelCount: Int) {
        if (resampler == null || sampleRate != rate) resampler = Resampler(sampleRate)
        resampler?.reset()
        rate = sampleRate
        channels = channelCount
        total = 0
        framesWritten = 0
        heardFrame = -1
        next = -1
    }

    @Synchronized
    fun stop() {
        channels = 0
    }

    /** [length] bytes of 16-bit samples from the absolute [position] of [buffer], which is left as it is. */
    @Synchronized
    fun write(buffer: ByteBuffer, position: Int, length: Int) {
        val resampler = resampler ?: return
        if (channels == 0) return
        val samples = buffer.duplicate().order(ByteOrder.nativeOrder())
        val frames = length / (2 * channels)
        val scale = 1f / (32768f * channels)
        var at = position
        repeat(frames) {
            var sum = 0
            repeat(channels) {
                sum += samples.getShort(at)
                at += 2
            }
            resampler.push(sum * scale) { ring[(total++ and MASK).toInt()] = it }
        }
        framesWritten += frames
    }

    fun write(bytes: ByteArray) = write(ByteBuffer.wrap(bytes), 0, bytes.size)

    /** The track says its [frame] (counted since [start]) is heard at [atNs], in System.nanoTime() time. */
    @Synchronized
    fun onPlayed(frame: Long, atNs: Long) {
        // Right after a flush some devices still report the position they were at before it.
        if (frame <= 0 || frame > framesWritten) return
        heardFrame = frame
        heardAtNs = atNs
    }

    /** Adds to [out] what is heard from [atNs] on. */
    @Synchronized
    fun addTo(out: FloatArray, atNs: Long) {
        if (channels == 0 || heardFrame < 0) return
        val frame = heardFrame + (atNs - heardAtNs) * rate / 1e9
        val wanted = (frame * RATE / rate).roundToLong()
        // Read straight on while the clocks agree: following every wobble of the timestamps would make the
        // echo jump about, and the filter would never settle.
        if (next < 0 || abs(wanted - next) > MAX_SLIP) next = wanted
        val volume = gain
        for (i in out.indices) {
            val at = next + i
            if (at >= 0 && at < total && at >= total - CAPACITY) out[i] += ring[(at and MASK).toInt()] * volume
        }
        next += out.size
    }

    /** Converts to 16 kHz with a windowed-sinc low-pass filter, a sample at a time. */
    private class Resampler(private val inRate: Int) {
        private val cutoff = 0.46 * min(RATE, inRate) / inRate // cycles per input sample
        private val half = ceil(4 / cutoff).toInt()
        private val kernel = Array(PHASES) { phase ->
            FloatArray(2 * half) { i ->
                val x = i - half + 1 - phase.toDouble() / PHASES
                val sinc = if (abs(x) < 1e-9) 2 * cutoff else sin(2 * PI * cutoff * x) / (PI * x)
                (sinc * (0.5 + 0.5 * cos(PI * x / half)).coerceAtLeast(0.0)).toFloat()
            }
        }
        private val history = FloatArray(Integer.highestOneBit(2 * half) * 2)
        private var pushed = 0L
        private var made = 0L

        fun reset() {
            history.fill(0f)
            pushed = 0
            made = 0
        }

        inline fun push(sample: Float, emit: (Float) -> Unit) {
            history[(pushed++ and (history.size - 1).toLong()).toInt()] = sample
            while (true) {
                val at = made * inRate
                val whole = at / RATE
                if (whole + half >= pushed) return
                emit(at(whole, ((at % RATE) * PHASES / RATE).toInt()))
                made++
            }
        }

        private fun at(whole: Long, phase: Int): Float {
            val k = kernel[phase]
            val first = whole - half + 1
            val mask = (history.size - 1).toLong()
            var sum = 0f
            for (i in k.indices) sum += k[i] * history[((first + i) and mask).toInt()]
            return sum
        }
    }

    companion object {
        private const val RATE = 16000
        private const val CAPACITY = 1 shl 16 // 4 s
        private const val MASK = (CAPACITY - 1).toLong()
        private const val PHASES = 160
        private const val MAX_SLIP = RATE * 20L / 1000

        /** Music Assistant's music (Sendspin). */
        val music = PlayedAudio()

        /** The assistant's voice. */
        val voice = PlayedAudio()
    }
}
