package com.msp1974.vacompanion.wyoming

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WyomingPacketLogTest {
    private fun toast(message: String) = WyomingPacket("custom-event", buildJsonObject {
        put("event_type", "action")
        put("action", "toast-message")
        put("payload", buildJsonObject { put("message", message) }.toString())
    })

    @Test
    fun `the upload key is not logged`() {
        assertFalse("s3cret" in toast("vaca-capture:config|http://ha.test/api|s3cret").toMap().toString())
    }

    @Test
    fun `other messages are logged as before`() {
        assertTrue("hola" in toast("hola").toMap().toString())
    }
}
