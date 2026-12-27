package com.msp1974.vacompanion.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BluetoothSpeakerTest {
    @Test
    fun readsTheAddress() {
        assertEquals("EC:81:93:00:00:01", BluetoothSpeaker.parse("vaca-speaker:EC:81:93:00:00:01"))
        assertEquals("EC:81:93:00:00:01", BluetoothSpeaker.parse("vaca-speaker:ec:81:93:00:00:01"))
    }

    @Test
    fun refusesAnythingElse() {
        listOf("vaca-speaker:", "vaca-speaker:EC:81:93:00:00", "vaca-speaker:EC:81:93:00:00:01:02", "vaca-speaker:EC-81-93-00-00-01", "vaca-update:1")
            .forEach { assertNull(it, BluetoothSpeaker.parse(it)) }
    }
}
