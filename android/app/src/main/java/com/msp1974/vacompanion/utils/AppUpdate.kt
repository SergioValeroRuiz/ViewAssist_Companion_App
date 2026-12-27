package com.msp1974.vacompanion.utils

import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.IntentCompat
import androidx.core.content.edit
import androidx.core.content.pm.PackageInfoCompat
import com.msp1974.vacompanion.MainActivity
import com.msp1974.vacompanion.R
import com.msp1974.vacompanion.broadcasts.BroadcastSender
import com.msp1974.vacompanion.device.FixedScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import timber.log.Timber
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Updates this app over Wi-Fi with an APK that Home Assistant hands out. It is asked for with a
 * toast-message action whose text is
 *   vaca-update:<build>|<sha256>|<url>
 *
 * From Android 12 an app may update itself without anybody touching the device, if it has the
 * permission "Install unknown apps"; otherwise Android asks. Either way Android itself refuses an APK that is not signed with the key of this one.
 */
class AppUpdate(private val context: Context, private val scope: CoroutineScope) {

    data class Order(val build: Long, val sha256: String, val url: String)

    /** True when [message] was an update command and must not be shown. */
    fun handleCommand(message: String): Boolean {
        if (!message.startsWith(PREFIX)) return false
        val order = parse(message)
        val installed = installedBuild(context)
        when {
            order == null -> Timber.w("App update: malformed command")
            order.build <= installed -> Timber.i("App update: $installed is already installed")
            !running.compareAndSet(false, true) -> Timber.i("App update: already running")
            else -> scope.launch(Dispatchers.IO) {
                try {
                    install(order)
                } catch (e: Exception) {
                    Timber.e("App update failed: $e")
                    BroadcastSender.sendBroadcast(context, BroadcastSender.TOAST_MESSAGE, "No he podido actualizar la app: ${e.message}")
                } finally {
                    running.set(false)
                }
            }
        }
        return true
    }

    private fun install(order: Order) {
        Timber.i("App update: downloading ${order.build}")
        val installer = context.packageManager.packageInstaller
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }

        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                download(order, session)
                rememberToReopen(context)
                Timber.i("App update: installing ${order.build}")
                val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val result = PendingIntent.getBroadcast(
                    context, id, Intent(context, AppUpdateReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or mutable
                )
                session.commit(result.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    private fun download(order: Order, session: PackageInstaller.Session) {
        val connection = URL(order.url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 60_000
            if (connection.responseCode != 200) error("HTTP ${connection.responseCode}")
            val digest = MessageDigest.getInstance("SHA-256")
            session.openWrite("vaca.apk", 0, -1).use { out ->
                connection.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        digest.update(buffer, 0, read)
                        out.write(buffer, 0, read)
                    }
                }
                session.fsync(out)
            }
            if (digest.digest().joinToString("") { "%02x".format(it) } != order.sha256) error("descarga incompleta")
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        const val PREFIX = "vaca-update:"
        private val COMMAND = Regex("""vaca-update:(\d{1,9})\|([0-9a-f]{64})\|(https?://\S+)""")
        private const val REOPEN = "reopen"
        private const val CHANNEL = "app_update"
        private const val NOTIFICATION = 7301

        // One at a time, whichever satellite was asked.
        private val running = AtomicBoolean(false)

        fun parse(message: String): Order? =
            COMMAND.matchEntire(message)?.destructured?.let { (build, sha256, url) -> Order(build.toLong(), sha256, url) }

        fun installedBuild(context: Context): Long =
            PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(context.packageName, 0))

        private fun prefs(context: Context) = context.getSharedPreferences("app_update", Context.MODE_PRIVATE)

        /** Updating closes the app. On a phone in daily use it only comes back if it was in front. */
        private fun rememberToReopen(context: Context) {
            val process = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
            val inFront = process.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
            prefs(context).edit(commit = true) { putBoolean(REOPEN, inFront) }
        }

        /** Without this permission of Android, somebody has to accept each update on the screen. */
        fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

        /** Android only lets an app open itself with this permission, or as the home screen. */
        fun canReopen(context: Context): Boolean {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val launcher = context.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
            return Settings.canDrawOverlays(context) || launcher?.activityInfo?.packageName == context.packageName
        }

        fun reopen(context: Context) {
            val wasInFront = prefs(context).getBoolean(REOPEN, false)
            prefs(context).edit { remove(REOPEN) }
            if (!wasInFront && !FixedScreen.isOn(context)) return
            val open = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (canReopen(context)) {
                context.startActivity(open)
                return
            }
            // With the screen off this opens the app; with it on, it is a notification to tap.
            val tap = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE)
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_HIGH)
            )
            manager.notify(
                NOTIFICATION, NotificationCompat.Builder(context, CHANNEL)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle("App actualizada")
                    .setContentText("Toca para volver a abrirla")
                    .setCategory(NotificationCompat.CATEGORY_ALARM)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setContentIntent(tap)
                    .setFullScreenIntent(tap, true)
                    .setAutoCancel(true)
                    .build()
            )
        }
    }
}

/** What Android answers about the installation, and the first moment of the new version. */
class AppUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            Timber.i("App update: now ${AppUpdate.installedBuild(context)}")
            AppUpdate.reopen(context)
            return
        }
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // Android wants somebody to accept it on the screen.
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> Timber.i("App update: installed")
            // Somebody said no on the screen, or it was left halfway and this one replaces it.
            PackageInstaller.STATUS_FAILURE_ABORTED -> Timber.i("App update: cancelled")
            else -> {
                val why = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                Timber.e("App update refused by Android: $status $why")
                Toast.makeText(context, "Android no ha instalado la actualización: $why", Toast.LENGTH_LONG).show()
            }
        }
    }
}
