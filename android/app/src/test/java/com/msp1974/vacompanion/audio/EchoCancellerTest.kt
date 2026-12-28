package com.msp1974.vacompanion.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class EchoCancellerTest {

    private val rate = 16000
    private val read = 1280

    private fun noise(seconds: Int, level: Float, seed: Int): FloatArray {
        val random = Random(seed)
        return FloatArray(seconds * rate) { (random.nextFloat() * 2 - 1) * level }
    }

    /** What the microphone hears of [played]: a few reflections, the first after [delay] samples. */
    private fun echo(played: FloatArray, delay: Int): FloatArray = FloatArray(played.size) { i ->
        var sum = 0f
        for ((after, strength) in listOf(0 to 0.5f, 37 to -0.3f, 210 to 0.2f, 900 to 0.1f)) {
            val at = i - delay - after
            if (at in played.indices) sum += played[at] * strength
        }
        sum
    }

    private fun shorts(x: FloatArray) = ShortArray(x.size) { (x[it] * 32767).toInt().toShort() }

    private fun level(x: ShortArray, from: Int, to: Int): Double {
        var sum = 0.0
        for (i in from until to) sum += x[i].toDouble() * x[i]
        return 10 * log10(sum / (to - from) + 1e-9)
    }

    private fun run(canceller: EchoCanceller, mic: ShortArray): ShortArray {
        val out = ShortArray(mic.size)
        for (at in 0..mic.size - read step read) {
            canceller.process(mic.copyOfRange(at, at + read), at * 1_000_000_000L / rate).copyInto(out, at)
        }
        return out
    }

    /** Plays [music] so that sample n is heard at n / rate. */
    private fun canceller(music: FloatArray) = EchoCanceller { out, atNs, leadMs ->
        val first = ((atNs + (leadMs * 1_000_000).toLong()) * rate / 1_000_000_000L).toInt()
        for (i in out.indices) if (first + i in music.indices) out[i] += music[first + i]
    }

    @Test
    fun removesTheMusicAndLeavesTheVoice() {
        val music = noise(10, 0.4f, 1)
        val voice = FloatArray(music.size) { i ->
            if (i > 8 * rate) 0.02f * sin(2 * PI * 440 * i / rate).toFloat() else 0f
        }
        val heard = echo(music, 120)
        val mic = shorts(FloatArray(music.size) { heard[it] + voice[it] })
        val out = run(canceller(music), mic)

        val removed = level(mic, 6 * rate, 8 * rate) - level(out, 6 * rate, 8 * rate)
        assertTrue("only removed $removed dB", removed > 25)

        // How much of the voice is in the output, against what was said.
        var dot = 0.0
        var own = 0.0
        for (i in 9 * rate until 10 * rate - read) {
            dot += out[i] / 32767.0 * voice[i]
            own += voice[i].toDouble() * voice[i]
        }
        assertEquals(1.0, dot / own, 0.15)
    }

    @Test
    fun findsAnEchoThatComesMuchLaterThanTheDeviceSays() {
        val music = noise(14, 0.4f, 2)
        val canceller = canceller(music)
        val mic = shorts(echo(music, rate * 400 / 1000))
        val out = run(canceller, mic)
        assertEquals(-360f, canceller.leadMs, 5f)
        assertTrue(level(mic, 11 * rate, 13 * rate) - level(out, 11 * rate, 13 * rate) > 20)
    }

    @Test
    fun leavesTheMicrophoneAloneWhenNothingIsPlaying() {
        val mic = shorts(noise(2, 0.1f, 3))
        assertArrayEquals(mic, run(canceller(FloatArray(0)), mic))
    }

    @Test
    fun remembersWhatItLearnedAfterAPause() {
        val music = noise(16, 0.4f, 4)
        for (i in 6 * rate until 12 * rate) music[i] = 0f
        val mic = shorts(echo(music, 120))
        val out = run(canceller(music), mic)
        val from = 12 * rate + rate / 10
        assertTrue(level(mic, from, from + rate / 2) - level(out, from, from + rate / 2) > 20)
    }

    @Test
    fun passesAPartBlockAsItIs() {
        val mic = shorts(noise(1, 0.1f, 5)).copyOf(300)
        assertArrayEquals(mic, canceller(FloatArray(0)).process(mic, 0))
        assertEquals(0, canceller(FloatArray(0)).process(ShortArray(0), 0).size)
    }

    // ---- PlayedAudio ----------------------------------------------------------------------

    /** A stereo tone at [hz], as the bytes given to an AudioTrack. */
    private fun tone(hz: Int, sampleRate: Int, frames: Int): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) repeat(2) {
            buffer.putShort((16384 * sin(2 * PI * hz * i / sampleRate)).toInt().toShort())
        }
        return buffer
    }

    private fun rms(x: FloatArray) = sqrt(x.sumOf { it.toDouble() * it } / x.size)

    @Test
    fun givesWhatIsHeardAtTheTimeAsked() {
        for (sampleRate in listOf(48000, 44100, 22050, 16000)) {
            val played = PlayedAudio()
            played.start(sampleRate, 2)
            played.write(tone(500, sampleRate, sampleRate), 0, sampleRate * 4)
            // Frame 100 ms is heard at 5 s, so 5.2 s is 300 ms into the tone.
            played.onPlayed(sampleRate / 10L, 5_000_000_000)
            val out = FloatArray(1600)
            played.addTo(out, 5_200_000_000)
            val expected = FloatArray(1600) { 0.5f * sin(2 * PI * 500 * (0.3 + it / 16000.0)).toFloat() }
            val error = rms(FloatArray(1600) { out[it] - expected[it] })
            assertTrue("$sampleRate Hz: error $error", error < 0.02)
        }
    }

    @Test
    fun soundsTooHighFor16kHzDoNotFoldBack() {
        val played = PlayedAudio()
        played.start(48000, 2)
        played.write(tone(11000, 48000, 48000), 0, 48000 * 4)
        played.onPlayed(4800, 0)
        val out = FloatArray(1600)
        played.addTo(out, 200_000_000)
        assertTrue(rms(out) < 0.005)
    }

    @Test
    fun appliesTheVolumeAndAddsToWhatIsThere() {
        val played = PlayedAudio()
        played.start(16000, 2)
        played.write(tone(500, 16000, 16000), 0, 16000 * 4)
        played.onPlayed(1600, 0)
        played.gain = 0f
        val out = FloatArray(160) { 1f }
        played.addTo(out, 100_000_000)
        assertTrue(out.all { it == 1f })
    }

    @Test
    fun isSilentBeforeItIsHeardAndOnceStopped() {
        val played = PlayedAudio()
        val out = FloatArray(160)
        played.addTo(out, 0)
        played.start(16000, 2)
        played.write(tone(500, 16000, 8000), 0, 8000 * 4)
        played.addTo(out, 0)
        // A position left over from before a flush.
        played.onPlayed(1_000_000, 0)
        played.addTo(out, 0)
        assertTrue(out.all { it == 0f })
        played.onPlayed(1600, 0)
        // Past everything written.
        played.addTo(out, 2_000_000_000)
        assertTrue(out.all { it == 0f })
        played.stop()
        played.addTo(out, 0)
        assertTrue(out.all { it == 0f })
    }

    @Test
    fun readsStraightOnThroughSmallErrorsInTheTimestamps() {
        val played = PlayedAudio()
        played.start(16000, 2)
        played.write(tone(500, 16000, 32000), 0, 32000 * 4)
        val out = FloatArray(16000)
        val block = FloatArray(160)
        for (i in 0 until 100) {
            played.onPlayed(1600L + i * 160, i * 10_000_000L + if (i % 2 == 0) 4_000_000 else -4_000_000)
            block.fill(0f)
            played.addTo(block, i * 10_000_000L)
            block.copyInto(out, i * 160)
        }
        // A tone read without jumps never changes faster than it can.
        val steepest = 0.5 * 2 * PI * 500 / 16000
        for (i in 1 until out.size) assertTrue(kotlin.math.abs(out[i] - out[i - 1]) < steepest * 1.05)
    }

    @Test
    fun theTransformAndItsInverseGiveBackTheSamples() {
        val fft = Fft(64)
        val random = Random(6)
        val re = FloatArray(64) { random.nextFloat() }
        val im = FloatArray(64) { random.nextFloat() }
        val a = re.copyOf()
        val b = im.copyOf()
        fft.forward(a, b)
        assertEquals(re.sum(), a[0], 1e-4f)
        fft.inverse(a, b)
        assertArrayEquals(re, a, 1e-5f)
        assertArrayEquals(im, b, 1e-5f)
    }
}
