package com.msp1974.vacompanion.satellite

import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import com.msp1974.vacompanion.settings.APPConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import timber.log.Timber
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Sends [WakeCapture] clips to the review server on the local network. Off until Home Assistant
 * sends its address, as a toast-message action whose text starts with [PREFIX]:
 *   vaca-capture:config|<url>|<token>     vaca-capture:missed     vaca-capture:off
 */
class WakeCaptureUploader(
    context: Context,
    private val config: APPConfig,
    private val scope: CoroutineScope,
    busy: () -> Boolean,
    private val notify: (String) -> Unit,
) {
    private val prefs = prefs(context)
    val capture = WakeCapture(busy = busy, emit = ::send)

    init { refresh() }

    private fun refresh() {
        config.wakeCaptureEnabled = !prefs.getString("url", "").isNullOrEmpty()
    }

    /** True when [message] was a capture command and must not be shown. */
    fun handleCommand(message: String): Boolean {
        if (!message.startsWith(PREFIX)) return false
        val parts = message.removePrefix(PREFIX).split('|')
        when (parts[0]) {
            "config" -> if (parts.size == 3 && WEB.containsMatchIn(parts[1])) prefs.edit { putString("url", parts[1].trimEnd('/')); putString("token", parts[2]) }
            "off" -> { prefs.edit { clear() }; capture.clear() }
            "missed" -> if (config.wakeCaptureEnabled) capture.onMissed()
        }
        refresh()
        return true
    }

    private fun send(clip: WakeCapture.Clip) {
        val url = prefs.getString("url", "").orEmpty()
        if (url.isEmpty()) return
        val token = prefs.getString("token", "").orEmpty()
        val meta = buildJsonObject {
            put("kind", clip.kind)
            put("wake_word", config.wakeWord)
            put("threshold", config.wakeWordThreshold)
            clip.meta.forEach { (k, v) -> put(k, v) }
        }.toString()
        scope.launch(Dispatchers.IO) {
            val ok = try {
                val body = ByteBuffer.allocate(clip.pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                body.asShortBuffer().put(clip.pcm)
                val c = URL("$url/clips").openConnection() as HttpURLConnection
                try {
                    c.requestMethod = "POST"
                    c.connectTimeout = 5000
                    c.readTimeout = 20000
                    c.doOutput = true
                    c.setFixedLengthStreamingMode(body.capacity())
                    c.setRequestProperty("Content-Type", "application/octet-stream")
                    c.setRequestProperty("Authorization", "Bearer $token")
                    c.setRequestProperty("X-Clip-Meta", Base64.encodeToString(meta.toByteArray(), Base64.NO_WRAP))
                    c.outputStream.use { it.write(body.array()) }
                    c.responseCode in 200..299
                } finally {
                    c.disconnect()
                }
            } catch (e: Exception) {
                Timber.w("Wake capture upload failed: ${e.message}")
                false
            }
            if (clip.kind == "missed") notify(if (ok) "Guardado. Lo revisas luego." else "No he podido guardarlo.")
        }
    }

    companion object {
        const val PREFIX = "vaca-capture:"
        const val CONFIG = "${PREFIX}config"
        private val WEB = Regex("^https?://")

        private fun prefs(context: Context) = context.getSharedPreferences("wake_capture", Context.MODE_PRIVATE)

        /** On unpairing: stop sending audio to the server this device used to belong to. */
        fun forget(context: Context, config: APPConfig) {
            config.wakeCaptureEnabled = false
            prefs(context).edit { clear() }
        }
    }
}
