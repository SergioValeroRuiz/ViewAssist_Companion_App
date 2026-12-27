package com.msp1974.vacompanion.audio

import android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
import android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
import android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
import android.media.AudioDeviceInfo.TYPE_USB_DEVICE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioOutputRouterTest {
    private val phone = listOf(TYPE_BUILTIN_EARPIECE, TYPE_BUILTIN_SPEAKER)

    private fun voice(outputs: List<Int>, chosen: Int?) = AudioOutputRouter.voiceOutput(outputs, chosen) { it }

    @Test
    fun theVoiceStaysOnThePhoneWithABluetoothSpeaker() {
        assertEquals(TYPE_BUILTIN_SPEAKER, voice(phone + TYPE_BLUETOOTH_A2DP, TYPE_BLUETOOTH_A2DP))
        // on automatic, Android would send it to the speaker
        assertEquals(TYPE_BUILTIN_SPEAKER, voice(phone + TYPE_BLUETOOTH_A2DP, null))
    }

    @Test
    fun withoutOneNothingChanges() {
        assertNull(voice(phone, null))
        assertEquals(TYPE_BUILTIN_SPEAKER, voice(phone, TYPE_BUILTIN_SPEAKER))
        assertEquals(TYPE_USB_DEVICE, voice(phone + TYPE_USB_DEVICE + TYPE_BLUETOOTH_A2DP, TYPE_USB_DEVICE))
    }
}
