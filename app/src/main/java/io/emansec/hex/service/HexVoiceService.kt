package io.emansec.hex.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.emansec.hex.HexApplication
import io.emansec.hex.MainActivity
import io.emansec.hex.R

class HexVoiceService : Service() {

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE_BUBBLE -> {
                val prefs = HexApplication.instance.preferences
                prefs.update { it.copy(bubbleEnabled = !it.bubbleEnabled) }
                if (!prefs.settings.value.bubbleEnabled) {
                    isRunning = false
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
            }
            ACTION_STOP -> {
                HexApplication.instance.preferences.update { it.copy(bubbleEnabled = false) }
                isRunning = false
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }

        val snap = PermissionHelper.inspect(this)
        if (!snap.microphoneGranted) {
            isRunning = false
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification()
        val promoted = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        }.getOrDefault(false)

        if (!promoted) {
            isRunning = false
            stopSelf()
            return START_NOT_STICKY
        }

        isRunning = true
        HexApplication.instance.overlayController.syncAttachment()
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Hex Push-to-Talk Ativo",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Mantém o motor local TinyASR pronto para ditado instantâneo"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val pauseIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, HexVoiceService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val lang = HexApplication.instance.preferences.settings.value.languageMode.uppercase()
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_hex_tile)
            .setContentTitle("Hex Push-to-Talk pronto ($lang)")
            .setContentText("Segure a bolha para ditar offline no chat ou Ctrl+V")
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openIntent)
            .addAction(0, "Ocultar bolha", pauseIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "hex_voice_ready"
        private const val NOTIFICATION_ID = 4201
        const val ACTION_START = "io.emansec.hex.START"
        const val ACTION_TOGGLE_BUBBLE = "io.emansec.hex.TOGGLE_BUBBLE"
        const val ACTION_STOP = "io.emansec.hex.STOP"

        @Volatile
        var isRunning: Boolean = false
            private set

        fun startIfPermitted(context: Context) {
            if (isRunning) return
            val snap = PermissionHelper.inspect(context)
            if (!snap.microphoneGranted) return
            if (!HexApplication.instance.preferences.settings.value.bubbleEnabled) return
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, HexVoiceService::class.java).setAction(ACTION_START)
                )
            }
        }
    }
}
