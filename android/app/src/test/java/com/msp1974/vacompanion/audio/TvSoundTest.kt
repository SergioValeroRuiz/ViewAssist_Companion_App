package com.msp1974.vacompanion.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.ln
import kotlin.math.log10
import kotlin.random.Random

/** A TV, a box, a Wi-Fi and a microphone, each with its own clock, without waiting for real time. */
class TvSoundTest {

    private val rate = 16000
    private val read = 1280
    private val second = 1_000_000_000L

    /**
     * Noise as the TV sounds it: [echoMs] after it leaves the box (less than 0: before it arrives). The TV's
     * clock runs [ppm] faster than the microphone's. Returns dB removed in each second.
     */
    private fun removed(
        seconds: Int,
        ppm: Double = 0.0,
        echoMs: Double = 0.0,
        lost: Double = 0.0,
        silentFrom: Int = Int.MAX_VALUE,
        silentTo: Int = Int.MAX_VALUE,
        restartsAt: Int = Int.MAX_VALUE,
        log: (String) -> Unit = {},
    ): List<Double> {
        val random = Random(1)
        val tvRate = rate * (1 + ppm * 1e-6)
        // Slow noise, so that reading it between two samples is easy for the test too.
        val tv = FloatArray(((seconds + 2) * tvRate).toInt())
        val smooth = FloatArray(4)
        for (i in tv.indices) {
            var x = random.nextFloat() * 4 - 2
            for (k in smooth.indices) {
                smooth[k] += 0.4f * (x - smooth[k])
                x = smooth[k]
            }
            tv[i] = if (i / rate in silentFrom until silentTo) 0f else x
        }
        fun heard(at: Double): Float {
            val i = at.toInt()
            if (at < 0 || i + 1 >= tv.size) return 0f
            return ((1 - (at - i)) * tv[i] + (at - i) * tv[i + 1]).toFloat()
        }

        var now = 0L
        val sound = TvSound(log)
        val canceller = EchoCanceller(log, sound, clock = { now }) { _, _, _ -> }
        // When each packet of 10 ms (with the two before) arrives: at least 3 ms, and now and then many more.
        val packets = (0 until (seconds * tvRate / 160).toInt()).filter { random.nextDouble() >= lost }.map { p ->
            val late = 0.003 - 0.004 * ln(1 - random.nextDouble()) + if (random.nextInt(200) == 0) 0.05 else 0.0
            p to (((p + 1) * 160 / tvRate + late) * second).toLong()
        }.sortedBy { it.second }
        var packet = 0
        val before = DoubleArray(seconds)
        val after = DoubleArray(seconds)
        for (r in 0 until seconds * rate / read) {
            val at = r * read
            now = (at + read) * second / rate + 5_000_000
            while (packet < packets.size && packets[packet].second <= now) {
                val (p, arrived) = packets[packet++]
                val from = maxOf(0, p - 2) * 160
                if (p * 160 / rate in silentFrom until silentTo) continue
                val again = p * 160 / rate >= restartsAt
                sound.receive(if (again) 8 else 7, from.toLong() - if (again) restartsAt * rate else 0, (p + 1) * 160 - from, arrived) { tv[from + it] }
            }
            val mic = ShortArray(read) { i ->
                val t = (at + i).toDouble() / rate - echoMs / 1000
                (32767 * (0.5f * heard(t * tvRate) - 0.2f * heard((t - 0.013) * tvRate))).toInt().toShort()
            }
            val out = canceller.process(mic, at * second / rate + random.nextLong(200_000))
            for (i in 0 until read) {
                before[(at + i) / rate] += mic[i].toDouble() * mic[i]
                after[(at + i) / rate] += out[i].toDouble() * out[i]
            }
        }
        return before.zip(after) { a, b -> 10 * log10((a + 1) / (b + 1)) }
    }

    private fun check(removed: List<Double>, from: Int, atLeast: Double) {
        val worst = removed.drop(from).min()
        assertTrue("only $worst dB: ${removed.map { it.toInt() }}", worst > atLeast)
    }

    @Test
    fun removesTheTvWithClocksThatDiffer() {
        for (ppm in listOf(0.0, 25.0, -80.0)) check(removed(100, ppm), 60, 20.0)
    }

    @Test
    fun removesItSoon() = check(removed(20), 8, 15.0)

    @Test
    fun removesItWhereverItComesFrom() {
        for (echoMs in listOf(-50.0, 20.0, 250.0)) check(removed(30, echoMs = echoMs), 20, 15.0)
    }

    @Test
    fun losingPacketsHardlyMatters() = check(removed(40, 25.0, lost = 0.02), 30, 14.0)

    @Test
    fun goesOnAfterTheTvHasBeenOff() = check(removed(90, 25.0, silentFrom = 40, silentTo = 60), 75, 18.0)

    @Test
    fun goesOnWhenTheBoxStartsAgain() = check(removed(70, 25.0, restartsAt = 40), 60, 15.0)

    @Test
    fun holdsTheMicrophoneBackOnlyWhileTheTvSounds() {
        var now = 0L
        val sound = TvSound()
        val canceller = EchoCanceller(tv = sound, clock = { now }) { _, _, _ -> }
        var count = 0
        fun hear(): ShortArray = canceller.process(ShortArray(read) { (count++ % 1000 + 1).toShort() }, now)
        assertEquals(1.toShort(), hear()[0])
        assertFalse(canceller.isHolding)
        now = second
        sound.receive(1, 0, 160, now) { 0f }
        assertArrayEquals(ShortArray(read), hear())
        assertArrayEquals(ShortArray(read), hear())
        // Nothing is lost: it goes on where it was, 160 ms later.
        assertEquals((read % 1000 + 1).toShort(), hear()[0])
        assertTrue(canceller.isHolding)
        now = 7 * second
        assertEquals((4 * read % 1000 + 1).toShort(), hear()[0])
        assertFalse(canceller.isHolding)
    }

    @Test
    fun rubbishIsIgnored() {
        val sound = TvSound()
        sound.receive(1, -5, 160, 1) { 1f }
        sound.receive(1, 0, 0, 1) { 1f }
        sound.receive(1, 0, 1_000_000, 1) { 1f }
        assertFalse(sound.isSounding(2))
        sound.receive(1, Long.MAX_VALUE - 10, 160, 1) { 1f }
        sound.addTo(FloatArray(256), 0, 40f)
    }

    /** With the messages that `tv_sound.py` sends. */
    @Test
    fun asksTheBoxAndUnderstandsIt() {
        DatagramSocket(0, InetAddress.getLoopbackAddress()).use { box ->
            box.soTimeout = 5000
            val sound = TvSound()
            TvSoundReceiver(sound, box.localPort, { listOf(InetAddress.getLoopbackAddress()) }).use {
                val asked = DatagramPacket(ByteArray(64), 64)
                box.receive(asked)
                assertEquals(9, asked.length)
                assertEquals("TVS1?", String(asked.data, 0, 5))
                val token = asked.data.copyOfRange(5, 9)

                fun answer(token: ByteArray, first: Long, value: Short) {
                    val samples = ByteBuffer.allocate(320).order(ByteOrder.LITTLE_ENDIAN)
                    repeat(160) { samples.putShort(value) }
                    val message = ByteBuffer.allocate(341).put("TVS1A".toByteArray()).put(token).putInt(99).putLong(first).put(samples.array()).array()
                    box.send(DatagramPacket(message, message.size, asked.socketAddress))
                }
                answer(byteArrayOf(1, 2, 3, 4), 0, 1) // of somebody who did not hear it ask
                box.send(DatagramPacket("TVS1A".toByteArray(), 5, asked.socketAddress))
                Thread.sleep(200)
                assertFalse(sound.isSounding(System.nanoTime()))
                var done = false
                val sender = thread {
                    var i = 0
                    while (!done) {
                        answer(token, i++ * 160L, 8192)
                        Thread.sleep(10)
                    }
                }
                val out = FloatArray(256)
                val end = System.nanoTime() + 5 * second
                while (out[0] == 0f && System.nanoTime() < end) {
                    out.fill(0f)
                    sound.addTo(out, System.nanoTime() - 160_000_000, 40f)
                    Thread.sleep(16)
                }
                assertEquals(0.25f, out[0], 0.01f)
                assertTrue(sound.isSounding(System.nanoTime()))
                done = true
                sender.join()
            }
        }
    }
}
