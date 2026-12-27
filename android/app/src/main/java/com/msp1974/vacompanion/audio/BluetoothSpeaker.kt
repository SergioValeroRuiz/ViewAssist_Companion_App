package com.msp1974.vacompanion.audio

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import com.msp1974.vacompanion.settings.APPConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import timber.log.Timber

/**
 * Connects this device to a Bluetooth speaker that it is already paired with, and plays through it.
 * Android only does it on its own when Bluetooth is turned on, not when the speaker is. Home Assistant
 * asks for it, once it has turned the speaker on, with a toast-message action whose text is
 *   vaca-speaker:<Bluetooth address>
 */
class BluetoothSpeaker(
    private val context: Context,
    private val config: APPConfig,
    private val scope: CoroutineScope,
) {
    private var job: Job? = null

    /** True when [message] was a speaker command and must not be shown. */
    fun handleCommand(message: String): Boolean {
        if (!message.startsWith(PREFIX)) return false
        val address = parse(message)
        if (address == null) {
            Timber.w("Speaker: malformed command")
            return true
        }
        job?.cancel()
        job = scope.launch(Dispatchers.IO) {
            try {
                connect(address)
                playThrough(address)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Home Assistant sees that the output has not changed, and tells it.
                Timber.w("Speaker: ${e.cause ?: e}")
            }
        }
        return true
    }

    @SuppressLint("MissingPermission")   // without it, a SecurityException that ends in the log
    private suspend fun connect(address: String) {
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (adapter?.isEnabled != true) error("Bluetooth is off")
        val device = adapter.getRemoteDevice(address)
        val a2dp = a2dp(adapter)
        try {
            // One that has just been turned on takes a few seconds to answer.
            repeat(ATTEMPTS) { attempt ->
                when (a2dp.getConnectionState(device)) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        Timber.i("Speaker: connected")
                        return
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        val asked = requestConnection(a2dp, device)
                        Timber.i("Speaker: attempt ${attempt + 1}, Android ${if (asked) "is connecting" else "refuses"}")
                        if (!asked && device.bondState != BluetoothDevice.BOND_BONDED) error("not paired with this device")
                    }
                }
                delay(ATTEMPT_MS)
            }
            error("it does not connect")
        } finally {
            adapter.closeProfileProxy(BluetoothProfile.A2DP, a2dp)
        }
    }

    private suspend fun a2dp(adapter: BluetoothAdapter): BluetoothA2dp {
        val proxy = CompletableDeferred<BluetoothA2dp>()
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, service: BluetoothProfile) {
                proxy.complete(service as BluetoothA2dp)
            }

            override fun onServiceDisconnected(profile: Int) = Unit
        }
        if (!adapter.getProfileProxy(context.applicationContext, listener, BluetoothProfile.A2DP)) error("no A2DP on this device")
        return withTimeout(PROXY_MS) { proxy.await() }
    }

    /**
     * What Android's own Bluetooth settings call when a speaker is tapped. It is not in the public
     * API, but apps may use it: up to Android 13 it only asks for BLUETOOTH_CONNECT.
     */
    private fun requestConnection(a2dp: BluetoothA2dp, device: BluetoothDevice): Boolean =
        BluetoothA2dp::class.java.getMethod("connect", BluetoothDevice::class.java).invoke(a2dp, device) == true

    /** Android gives the speaker a new id every time that it connects, so it has to be chosen again. */
    private suspend fun playThrough(address: String) {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        repeat(OUTPUT_ATTEMPTS) {
            val speakers = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
            val speaker = speakers.firstOrNull { Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && it.address == address }
                ?: speakers.singleOrNull()
            if (speaker != null) {
                config.audioOutputId = speaker.id
                Timber.i("Speaker: playing through it")
                return
            }
            delay(OUTPUT_MS)
        }
        error("connected, but Android does not offer it as an output")
    }

    companion object {
        const val PREFIX = "vaca-speaker:"
        private val COMMAND = Regex("""vaca-speaker:((?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2})""")
        // Together, somewhat less than what Home Assistant waits.
        private const val ATTEMPTS = 16
        private const val ATTEMPT_MS = 1500L
        private const val PROXY_MS = 3000L
        private const val OUTPUT_ATTEMPTS = 10
        private const val OUTPUT_MS = 300L

        /** The address, as Android wants it: in capitals. */
        fun parse(message: String): String? = COMMAND.matchEntire(message)?.groupValues?.get(1)?.uppercase()
    }
}
