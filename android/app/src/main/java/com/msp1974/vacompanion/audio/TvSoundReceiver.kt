package com.msp1974.vacompanion.audio

import timber.log.Timber
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * Asks the network, every few seconds, for what the TV sounds, and puts what comes back in [sound].
 *
 * It is answered by a box next to the TV that listens to its optical output (`tv-sound` in the `home-nas`
 * repository, where the messages are described). Without one nothing comes, and nothing changes.
 */
class TvSoundReceiver(
    private val sound: TvSound,
    private val port: Int = PORT,
    private val targets: () -> List<InetAddress> = ::broadcastAddresses,
    private val clock: () -> Long = System::nanoTime,
) : AutoCloseable {

    // Only the answers that carry it are for this device, and from somebody who heard it ask.
    private val token = Random.nextInt()

    @Volatile private var closed = false
    @Volatile private var socket: DatagramSocket? = null
    private var box: InetAddress? = null
    private var askedNs = 0L
    private var heardNs = 0L
    private var sounding: Boolean? = null
    private val asked = mutableSetOf<String>() // what is already in the log

    private val worker = thread(name = "tv-sound", isDaemon = true) {
        while (!closed) {
            try {
                DatagramSocket(null).use {
                    socket = it
                    it.broadcast = true
                    it.receiveBufferSize = 1 shl 17
                    it.soTimeout = 1000
                    it.bind(InetSocketAddress(0))
                    listen(it)
                }
            } catch (e: Exception) {
                if (closed) break
                Timber.d("TV sound: ${e.message}")
                runCatching { Thread.sleep(RETRY_MS) }
            }
        }
    }

    private fun listen(socket: DatagramSocket) {
        val packet = DatagramPacket(ByteArray(2048), 2048)
        ask(socket)
        while (!closed) {
            try {
                packet.length = packet.data.size
                socket.receive(packet)
                handle(packet, clock())
            } catch (_: SocketTimeoutException) {
                // Nobody answers, or the TV is off.
            }
            if (clock() - askedNs > ASK_EVERY_NS) ask(socket)
        }
    }

    private fun ask(socket: DatagramSocket) {
        askedNs = clock()
        val message = ByteBuffer.allocate(9).put(MAGIC).put('?'.code.toByte()).putInt(token).array()
        // Straight to the box while it answers: a broadcast can get lost.
        val known = box?.takeIf { clock() - heardNs < FORGET_NS }
        if (known == null && box != null) {
            box = null
            told(null)
        }
        for (target in known?.let { listOf(it) } ?: targets()) {
            val sent = runCatching { socket.send(DatagramPacket(message, message.size, target, port)) }
            val result = "asking at $target" + (sent.exceptionOrNull()?.let { ": ${it.message}" } ?: "")
            if (known == null && asked.add(result)) Timber.i("TV sound: $result")
        }
    }

    private fun handle(packet: DatagramPacket, nowNs: Long) {
        val data = ByteBuffer.wrap(packet.data, 0, packet.length)
        if (packet.length < 9 || MAGIC.any { it != data.get() }) return
        val kind = data.get().toInt().toChar()
        if (data.getInt() != token) return
        when (kind) {
            'A' -> {
                if (data.remaining() < 14) return
                val stream = data.getInt()
                val first = data.getLong()
                val samples = data.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                sound.receive(stream, first, samples.remaining(), nowNs) { samples.get(it) / 32768f }
            }
            'Q' -> {}
            else -> return
        }
        box = packet.address
        heardNs = nowNs
        told(kind == 'A')
    }

    private fun told(now: Boolean?) {
        if (now == sounding) return
        sounding = now
        Timber.i("TV sound: " + when (now) {
            true -> "coming from ${box?.hostAddress}"
            false -> "the box at ${box?.hostAddress} says the TV is quiet"
            null -> "the box does not answer"
        })
    }

    /** Doesn't wait: this is called from the main thread too. */
    override fun close() {
        closed = true
        socket?.close()
        worker.interrupt()
    }

    companion object {
        const val PORT = 10951
        private val MAGIC = "TVS1".toByteArray()
        private const val ASK_EVERY_NS = 4_000_000_000L
        private const val FORGET_NS = 15_000_000_000L
        private const val RETRY_MS = 5_000L

        /** Where to shout: some networks drop 255.255.255.255, and none the address of its own. */
        fun broadcastAddresses(): List<InetAddress> = runCatching {
            NetworkInterface.getNetworkInterfaces().asSequence().filter { it.isUp && !it.isLoopback }
                .flatMap { it.interfaceAddresses }.mapNotNull { it.broadcast }.distinct().toList()
        }.getOrNull()?.ifEmpty { null } ?: listOf(InetAddress.getByName("255.255.255.255"))
    }
}
