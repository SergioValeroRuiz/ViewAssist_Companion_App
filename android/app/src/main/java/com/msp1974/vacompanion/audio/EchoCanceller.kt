package com.msp1974.vacompanion.audio

import kotlin.math.roundToInt

/**
 * Takes what this device is playing out of what its microphone hears, so that the wake word and what
 * follows are understood over music.
 *
 * [played] adds to an array what the speaker sounds from a given moment on (System.nanoTime()), at 16 kHz.
 */
class EchoCanceller(
    private val log: (String) -> Unit = {},
    private val played: (out: FloatArray, atNs: Long) -> Unit = { out, atNs ->
        PlayedAudio.music.addTo(out, atNs)
        PlayedAudio.voice.addTo(out, atNs)
    },
) {
    private val filter = EchoFilter()
    private val finder = EchoDelayFinder()
    private val reference = FloatArray(BLOCK)
    private var mic = FloatArray(0)
    private var playingBlocks = 0

    /** How far ahead of the microphone the reference is read, so that its echo always comes after it. */
    var leadMs = LEAD_MS
        private set

    /** [samples], the first of which was captured at [atNs], without the echo. A part block is passed as it is. */
    fun process(samples: ShortArray, atNs: Long): ShortArray {
        if (mic.size < samples.size) mic = FloatArray(samples.size)
        for (i in samples.indices) mic[i] = samples[i] / 32768f
        val whole = samples.size / BLOCK * BLOCK
        for (offset in 0 until whole step BLOCK) {
            reference.fill(0f)
            played(reference, atNs + offset * NS_PER_SAMPLE + (leadMs * 1_000_000).toLong())
            val playing = reference.any { it != 0f }
            val delayMs = if (playing) finder.add(mic, offset, reference, BLOCK) else null
            filter.process(mic, offset, reference)
            if (playing && ++playingBlocks % LOG_EVERY == 0) {
                log("removing %.0f dB, reference %.0f ms ahead".format(filter.reductionDb, leadMs))
            }
            // Outside what the filter covers comfortably: read the reference from elsewhere and learn again.
            if (delayMs != null && (delayMs < MIN_DELAY_MS || delayMs > MAX_DELAY_MS)) {
                val better = (leadMs - (delayMs - LEAD_MS)).coerceIn(EARLIEST_LEAD_MS, LATEST_LEAD_MS)
                if (better != leadMs) {
                    log("echo found at %.0f ms, reference now read %.0f ms ahead".format(delayMs, better))
                    leadMs = better
                    filter.reset()
                    finder.reset()
                }
            }
        }
        return ShortArray(samples.size) { i ->
            if (i < whole) (mic[i] * 32768f).roundToInt().coerceIn(-32768, 32767).toShort() else samples[i]
        }
    }

    private companion object {
        const val BLOCK = EchoFilter.BLOCK
        const val NS_PER_SAMPLE = 1_000_000_000L / 16000
        const val LEAD_MS = 40f
        const val MIN_DELAY_MS = 8f
        const val MAX_DELAY_MS = 120f
        const val EARLIEST_LEAD_MS = -900f
        const val LATEST_LEAD_MS = 200f
        const val LOG_EVERY = 625 // 10 s
    }
}
