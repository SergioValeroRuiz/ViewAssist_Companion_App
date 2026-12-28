package com.msp1974.vacompanion.players

import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.IBinder
import androidx.media3.common.util.UnstableApi
import com.msp1974.vacompanion.audio.AudioOutputRouter
import com.msp1974.vacompanion.audio.PlayedAudio
import com.msp1974.vacompanion.device.DeviceManager
import com.msp1974.vacompanion.utils.Event
import com.msp1974.vacompanion.utils.EventListener
import dagger.hilt.android.AndroidEntryPoint
import timber.log.Timber
import javax.inject.Inject


@UnstableApi
@AndroidEntryPoint
class VoicePlayerService : Service(), EventListener {

    @Inject
    lateinit var deviceManager: DeviceManager

    private val config get() = deviceManager.config

    private lateinit var audioManager: AudioManager
    private var mediaPlayer: AudioTrack? = null
    private var focusRequest: AudioFocusRequest? = null
    var hasAudioFocus = false

    // Kept so that the microphone can leave the assistant's own voice out of what it hears.
    private val played = PlayedAudio.voice
    private val timestamp = AudioTimestamp()

    var isReady = false
    var isPlaying = false

    companion object {
        var sInstance: VoicePlayerService? = null
        const val EXTRA_ANSWER = "answer"
        const val DEFAULT_RATE = 22050
        const val DEFAULT_CHANNELS = 1
        const val DEFAULT_WIDTH = 2
    }

    val audioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    override fun onCreate() {
        super.onCreate()
        sInstance = this
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        config.eventBroadcaster.addListener(this)
    }

    override fun onEventTriggered(event: Event) {
        if (event.eventName == "audioOutputId") {
            mediaPlayer?.setPreferredDevice(AudioOutputRouter.resolveVoiceDevice(this, config))
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Also reached when the service is already running (see VoiceManager.start), where focus
        // may have been abandoned since.
        if (intent?.getBooleanExtra(EXTRA_ANSWER, false) == true && config.notificationVolume == 0) {
            giveTheMusicBack()
        } else if (!hasAudioFocus) {
            requestAudioFocus()
        }
        return START_NOT_STICKY
    }

    // In silence the answer is only read on the screen: there is no voice to turn the music down for.
    private fun giveTheMusicBack() {
        if (!hasAudioFocus) return
        abandonAudioFocus()
        MusicPlayerService.sInstance?.onVoicePlaybackEnded()
        config.eventBroadcaster.notifyEvent(Event("voicePlaybackEnded", "", ""))
    }

    private fun createPlayer(rate: Int, width: Int, channels: Int ): AudioTrack {
        val channels = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val encoding = if (width == 2) AudioFormat.ENCODING_PCM_16BIT else AudioFormat.ENCODING_PCM_8BIT

        val audioFormat = AudioFormat.Builder()
            .setSampleRate(rate)
            .setChannelMask(channels)
            .setEncoding(encoding)
            .build()

        return AudioTrack.Builder()
            .setAudioAttributes(audioAttributes)
            .setAudioFormat(audioFormat)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(
                AudioTrack.getMinBufferSize(
                    rate,
                    channels,
                    encoding
                )
            )
            .build()
            .apply { setPreferredDevice(AudioOutputRouter.resolveVoiceDevice(this@VoicePlayerService, config)) }
    }

    fun start(rate: Int, width: Int, channels: Int) {
        Timber.d("Playing voice audio")
        // Each AudioTrack holds buffer memory from a small per-process pool in AudioFlinger, so
        // a track replaced without release() leaks that memory until GC finalises it - enough
        // of them and the music player can no longer create its own track (error -12).
        releaseTrack()
        mediaPlayer = createPlayer(rate, width, channels)
        mediaPlayer?.setVolume(1.0f)
        played.gain = 1.0f
        // Only 16-bit audio can be kept. Assist never sends anything else.
        if (width == 2) played.start(rate, if (channels == 1) 1 else 2)

        try {
            mediaPlayer?.play()
            isReady = true
        } catch (e: Exception) {
            Timber.e("Error playing voice audio: $e")
        }
    }

    fun writeAudio(buffer: ByteArray) {
        if (!isReady) {
            Timber.w("Sending voice audio to non ready player")
            return
        }
        try {
            isPlaying = true
            // First, as the track plays while it is being written to.
            played.write(buffer)
            val writeResult = mediaPlayer?.write(buffer, 0, buffer.size) ?: 0
            if (writeResult < 0) {
                Timber.w("AudioTrack write failed with code $writeResult")
            }
            reportPlayed()
        } catch (e: Exception) {
            Timber.e("Error writing voice audio: $e")
        }
    }

    // The timestamp says when a frame is really heard; not every device has one, least of all at the start.
    private fun reportPlayed() {
        val track = mediaPlayer ?: return
        if (track.getTimestamp(timestamp)) {
            played.onPlayed(timestamp.framePosition, timestamp.nanoTime)
        } else {
            played.onPlayed(track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL, System.nanoTime())
        }
    }

    fun stop(force: Boolean, releaseAudioFocus: Boolean = true) {
        Timber.d("Stopping voice audio...")
        mediaPlayer?.let { track ->
            try {
                if (force) {
                    track.pause()
                    track.flush()
                } else {
                    track.stop()
                }
            } catch (e: Exception) {
                Timber.w("Error stopping voice audio: ${e.message}")
            }
            // Always release, even if pause/flush/stop threw - otherwise the track (and its
            // buffer memory) is orphaned.
            releaseTrack()
            if (releaseAudioFocus) abandonAudioFocus()
        }
    }

    private fun releaseTrack() {
        isReady = false
        isPlaying = false
        val track = mediaPlayer ?: return
        mediaPlayer = null
        played.stop()
        try {
            track.release()
        } catch (e: Exception) {
            Timber.w("Error releasing voice audio track: ${e.message}")
        }
    }

    @SuppressLint("UnsafeOptInUsageError")
    fun requestAudioFocus(): Boolean {
        @SuppressLint("UnsafeOptInUsageError")
        focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(audioAttributes)
            .setAcceptsDelayedFocusGain(true)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener { focusChange ->
                Timber.d("Voice onAudioFocusChanged: $focusChange")
                when (focusChange) {
                    AudioManager.AUDIOFOCUS_GAIN -> {
                        hasAudioFocus = true
                    }

                    AudioManager.AUDIOFOCUS_LOSS -> {
                        hasAudioFocus = false
                    }

                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                        hasAudioFocus = false
                    }

                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                        hasAudioFocus = false
                        mediaPlayer?.setVolume(0.2f)
                        played.gain = 0.2f
                    }
                }
            }
            .build()

        val result = audioManager.requestAudioFocus(focusRequest!!)

        hasAudioFocus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        Timber.d("Voice requestAudioFocus: $result")
        return hasAudioFocus
    }

    @SuppressLint("UnsafeOptInUsageError")
    fun abandonAudioFocus() {
        if (hasAudioFocus) audioManager.abandonAudioFocusRequest(focusRequest!!)
        hasAudioFocus = false
        Timber.d("Voice abandonAudioFocus")
    }

    override fun onDestroy() {
        config.eventBroadcaster.removeListener(this)
        stop(true)
        abandonAudioFocus()
        sInstance = null
        // Whoever turned the music down for it can turn it up again: with the player gone, nothing else will tell them.
        MusicPlayerService.sInstance?.onVoicePlaybackEnded()
        config.eventBroadcaster.notifyEvent(Event("voicePlaybackEnded", "", ""))
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

}
