package com.msp1974.vacompanion.satellite

/**
 * Keeps the last two minutes of microphone audio in memory and hands out short clips of wake word
 * mistakes: wakes, near misses (score rose but never fired) and, on request, the whole buffer.
 * Pure logic, no Android dependencies. Time is counted in samples received.
 */
class WakeCapture(
    private val rate: Int = 16000,
    bufferSeconds: Int = 120,
    private val busy: () -> Boolean = { false },
    private val emit: (Clip) -> Unit,
) {
    class Clip(val kind: String, val pcm: ShortArray, val meta: Map<String, String>)

    private class Wake(val at: Long, val score: Float) {
        var request = ""
        var response = ""
        var error = ""
        var done = false
    }

    private val ring = ShortArray(bufferSeconds * rate)
    private var total = 0L
    private val pending = LinkedHashMap<Long, Wake>()
    private val wakes = ArrayDeque<Long>()
    private var nearPeak = 0f
    private var nearPeakAt = 0L
    private var nearLastAt = 0L
    private var lastNearSent = Long.MIN_VALUE / 2
    private var lastWakeAt = Long.MIN_VALUE / 2

    @Synchronized
    fun onAudio(audio: ShortArray) {
        for (s in audio) {
            ring[(total % ring.size).toInt()] = s
            total++
        }
        flush()
    }

    @Synchronized
    fun onScore(score: Float) {
        if (score < NEAR_SCORE || busy() || total - lastWakeAt < 3L * rate) return
        if (score > nearPeak) {
            nearPeak = score
            nearPeakAt = total
        }
        nearLastAt = total
    }

    @Synchronized
    fun onWake(id: Long, score: Float) {
        nearPeak = 0f
        lastWakeAt = total
        wakes.addLast(total)
        pending[id] = Wake(total, score)
    }

    @Synchronized
    fun onRequest(id: Long, text: String) { pending[id]?.request = text }

    @Synchronized
    fun onResponse(id: Long, text: String) { pending[id]?.let { it.response = text; it.done = true } }

    @Synchronized
    fun onError(id: Long, text: String) { pending[id]?.let { it.error = text.ifEmpty { "error" }; it.done = true } }

    /** Forgets everything heard so far. */
    @Synchronized
    fun clear() {
        ring.fill(0)
        total = 0L
        pending.clear()
        wakes.clear()
        nearPeak = 0f
        lastNearSent = Long.MIN_VALUE / 2
        lastWakeAt = Long.MIN_VALUE / 2
    }

    /** The person says it did not hear them: hand over everything still in memory. */
    @Synchronized
    fun onMissed() {
        val from = maxOf(0L, total - ring.size)
        val pcm = slice(from, total)
        if (pcm.isEmpty()) return
        val offsets = wakes.filter { it >= from }.joinToString(",") { ((it - from) * 1000 / rate).toString() }
        emit(Clip("missed", pcm, mapOf("wakes_ms" to offsets)))
    }

    private fun flush() {
        while (wakes.isNotEmpty() && total - wakes.first() > ring.size) wakes.removeFirst()

        val it = pending.iterator()
        while (it.hasNext()) {
            val w = it.next().value
            val age = total - w.at
            if ((w.done && age >= POST_MS * rate / 1000) || age >= MAX_WAIT_S * rate) {
                it.remove()
                emit(Clip("wake", around(w.at), mapOf(
                    "score" to w.score.toString(), "request" to w.request.take(MAX_TEXT),
                    "response" to w.response.take(MAX_TEXT), "error" to w.error.take(MAX_TEXT),
                    "age_ms" to (age * 1000 / rate).toString(),
                )))
            }
        }

        if (nearPeak > 0f && total - nearLastAt >= POST_MS * rate / 1000) {
            val peak = nearPeak
            nearPeak = 0f
            if (total - lastNearSent >= NEAR_GAP_S * rate) {
                lastNearSent = total
                emit(Clip("near", around(nearPeakAt), mapOf(
                    "score" to peak.toString(),
                    "age_ms" to ((total - nearPeakAt) * 1000 / rate).toString(),
                )))
            }
        }
    }

    private fun around(at: Long) = slice(at - PRE_MS * rate / 1000, at + POST_MS * rate / 1000)

    private fun slice(from: Long, to: Long): ShortArray {
        val a = maxOf(from, total - ring.size, 0L)
        val b = minOf(to, total)
        if (b <= a) return ShortArray(0)
        return ShortArray((b - a).toInt()) { i -> ring[((a + i) % ring.size).toInt()] }
    }

    companion object {
        const val NEAR_SCORE = 0.1f
        const val PRE_MS = 2500L
        const val POST_MS = 1000L
        const val MAX_WAIT_S = 40L
        const val NEAR_GAP_S = 3L
        // The texts travel in an HTTP header, and Home Assistant rejects headers over 8 KB.
        const val MAX_TEXT = 500
    }
}
