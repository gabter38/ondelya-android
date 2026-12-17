package com.metrolist.android.ui.web

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.metrolist.android.R

/**
 * Garde Dandelya actif pendant la connexion Spotify dans le navigateur : sans service au premier
 * plan, Android peut tuer ou geler l'appli en arrière-plan et le retour sur 127.0.0.1:8989 échoue.
 */
class SpotifyCallbackService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        val notification =
            NotificationCompat
                .Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.spotify_login_notification_title))
                .setContentText(getString(R.string.spotify_login_notification_text))
                .setOngoing(true)
                .setSilent(true)
                .build()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                getSystemService(NotificationManager::class.java).createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        getString(R.string.spotify_login_notification_title),
                        NotificationManager.IMPORTANCE_LOW,
                    ),
                )
            }
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
            )
        } catch (_: RuntimeException) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "spotify_login"
        private const val NOTIFICATION_ID = 1401

        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, SpotifyCallbackService::class.java))
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, SpotifyCallbackService::class.java)) }
        }
    }
}
