package com.example.livemix

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/** Serviço em primeiro plano, obrigatório para capturar o áudio interno (VLC) via MediaProjection. */
class ProjectionService : Service() {
    companion object { var onForeground: (() -> Unit)? = null }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("livemix", "LiveMix", NotificationManager.IMPORTANCE_LOW))
        }
        val n = NotificationCompat.Builder(this, "livemix")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("LiveMix")
            .setContentText("A emitir / a captar áudio da media")
            .setOngoing(true).build()
        var type = 0
        if (Build.VERSION.SDK_INT >= 29) type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (Build.VERSION.SDK_INT >= 30) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        ServiceCompat.startForeground(this, 1, n, type)
        onForeground?.invoke(); onForeground = null
        return START_NOT_STICKY
    }
}
