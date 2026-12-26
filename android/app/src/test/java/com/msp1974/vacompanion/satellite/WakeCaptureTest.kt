package com.msp1974.vacompanion.satellite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeCaptureTest {
    private val clips = mutableListOf<WakeCapture.Clip>()
    private val capture = WakeCapture(rate = 1000, bufferSeconds = 10, emit = { clips.add(it) })

    private fun hear(seconds: Int, value: Short = 1) = repeat(seconds * 10) { capture.onAudio(ShortArray(100) { value }) }

    @Test
    fun `a wake is sent with the audio around it`() {
        hear(5)
        capture.onWake(1, 0.8f)
        capture.onRequest(1, "enciende la luz")
        capture.onResponse(1, "Hecho")
        hear(2)
        assertEquals("wake", clips.single().kind)
        assertEquals(3500, clips.single().pcm.size)
        assertEquals("enciende la luz", clips.single().meta["request"])
    }

    @Test
    fun `long texts are cut so the upload header stays small`() {
        hear(5)
        capture.onWake(1, 0.8f)
        capture.onRequest(1, "a".repeat(9000))
        capture.onResponse(1, "b".repeat(9000))
        hear(2)
        assertTrue(clips.single().meta.values.all { it.length <= WakeCapture.MAX_TEXT })
    }

    @Test
    fun `nothing heard before clear can be sent afterwards`() {
        hear(8, 7)
        capture.onWake(1, 0.8f)
        capture.clear()
        capture.onMissed()
        assertTrue(clips.isEmpty())
        hear(2, 1)
        capture.onMissed()
        assertEquals(2000, clips.single().pcm.size)
        assertTrue(clips.single().pcm.all { it == 1.toShort() })
    }
}
