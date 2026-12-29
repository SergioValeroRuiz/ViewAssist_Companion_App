package com.msp1974.vacompanion.audio

import kotlin.math.roundToInt

/** Adds to an array what sounds [leadMs] after the moment [atNs] (System.nanoTime()) on, at 16 kHz. */
fun interface EchoSource {
    fun addTo(out: FloatArray, atNs: Long, leadMs: Float)
}

/**
 * Takes out of what the microphone hears what this device is playing and, if [tv] is there, what the TV
 * sounds, so that the wake word and what follows are understood over them.
 *
 * The TV's sound comes over the Wi-Fi, later than through the air: while the TV sounds, what the microphone
 * hears is held back [TV_HOLD] samples to wait for it.
 */
class EchoCanceller(
    private val log: (String) -> Unit = {},
    private val tv: TvSound? = null,
    private val clock: () -> Long = System::nanoTime,
    played: EchoSource = EchoSource { out, atNs, leadMs ->
        PlayedAudio.music.addTo(out, atNs + (leadMs * 1_000_000).toLong())
        PlayedAudio.voice.addTo(out, atNs + (leadMs * 1_000_000).toLong())
    },
) {
    private val own = EchoRemover("own sound", EchoRemover.LATEST_LEAD_MS, log, source = played)
    // Looking further ahead than this it would ask for what has not come yet.
    private val fromTv = tv?.let { EchoRemover("TV", TV_LATEST_LEAD_MS, log, it::summary, it::addTo) }
    private var mic = FloatArray(0)
    private var held: FloatArray? = null

    /** How far ahead of the microphone the reference is read, so that its echo always comes after it. */
    val leadMs get() = own.leadMs

    /** The same, for the TV. */
    val tvLeadMs get() = fromTv?.leadMs ?: 0f

    /** Whether what [process] returns was heard [TV_HOLD] samples before what it was given. */
    val isHolding get() = held != null

    /**
     * [samples], the first of which was captured at [atNs], without the echo, or as many from a little earlier
     * while the TV sounds. A part block is passed as it is.
     */
    fun process(samples: ShortArray, atNs: Long): ShortArray {
        if (mic.size != samples.size) mic = FloatArray(samples.size)
        for (i in samples.indices) mic[i] = samples[i] / 32768f
        val from = hold(atNs)
        val whole = samples.size / BLOCK * BLOCK
        for (offset in 0 until whole step BLOCK) {
            own.process(mic, offset, from + offset * NS_PER_SAMPLE)
            fromTv?.process(mic, offset, from + offset * NS_PER_SAMPLE)
        }
        return ShortArray(samples.size) { (mic[it] * 32768f).roundToInt().coerceIn(-32768, 32767).toShort() }
    }

    // Changes what is in [mic] for what was heard earlier, if the TV sounds. Returns when that was.
    private fun hold(atNs: Long): Long {
        val sounding = tv?.isSounding(clock()) == true
        // Starting puts a short silence in what is heard, and stopping skips as much. The TV has just been
        // turned on, or off.
        if (sounding && held == null) held = FloatArray(TV_HOLD)
        if (!sounding) held = null
        val before = held ?: return atNs
        val all = before + mic
        all.copyInto(mic, 0, 0, mic.size)
        all.copyInto(before, 0, mic.size, all.size)
        return atNs - TV_HOLD * NS_PER_SAMPLE
    }

    companion object {
        private const val BLOCK = EchoFilter.BLOCK
        private const val NS_PER_SAMPLE = 1_000_000_000L / 16000

        /** 160 ms: the way of the sound through the box and the Wi-Fi, and what the TV itself may be early. */
        const val TV_HOLD = 10 * BLOCK
        private const val TV_LATEST_LEAD_MS = 110f
    }
}

/** Takes one sound out of the microphone: [source] says what it is, and this finds when and how it is heard. */
internal class EchoRemover(
    private val name: String,
    private val latestLeadMs: Float,
    private val log: (String) -> Unit,
    private val more: (() -> String)? = null,
    private val source: EchoSource,
) {
    private val filter = EchoFilter()
    private val finder = EchoDelayFinder()
    private val reference = FloatArray(BLOCK)
    private var playingBlocks = 0

    var leadMs = LEAD_MS
        private set

    /** The block of [mic] at [offset], captured at [atNs], in place. */
    fun process(mic: FloatArray, offset: Int, atNs: Long) {
        reference.fill(0f)
        source.addTo(reference, atNs, leadMs)
        val playing = reference.any { it != 0f }
        val delayMs = if (playing) finder.add(mic, offset, reference, BLOCK) else null
        filter.process(mic, offset, reference)
        if (playing && ++playingBlocks % LOG_EVERY == 0) {
            log("$name: removing %.0f dB, reference %.0f ms ahead".format(filter.reductionDb, leadMs) + (more?.let { ", " + it() } ?: ""))
        }
        // Outside what the filter covers comfortably: read the reference from elsewhere and learn again.
        if (delayMs != null && (delayMs < MIN_DELAY_MS || delayMs > MAX_DELAY_MS)) {
            val better = (leadMs - (delayMs - LEAD_MS)).coerceIn(EARLIEST_LEAD_MS, latestLeadMs)
            if (better != leadMs) {
                log("$name: echo found at %.0f ms, reference now read %.0f ms ahead".format(delayMs, better))
                leadMs = better
                filter.reset()
                finder.reset()
            }
        }
    }

    companion object {
        private const val BLOCK = EchoFilter.BLOCK
        private const val LEAD_MS = 40f
        private const val MIN_DELAY_MS = 8f
        private const val MAX_DELAY_MS = 120f
        private const val EARLIEST_LEAD_MS = -900f
        const val LATEST_LEAD_MS = 200f
        private const val LOG_EVERY = 625 // 10 s
    }
}
