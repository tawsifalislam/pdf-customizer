package com.pdfcustomizer.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

/**
 * Foreground service that keeps OCR running when the user leaves the app.
 * It polls [ProcessState] about once a second and updates the notification
 * with the current book, page and progress. The notification has a Stop
 * action that cancels the run cleanly (the pages already done are kept).
 */
class OcrForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "ocr_processing"
        const val NOTIF_ID = 1001
        const val ACTION_STOP = "com.pdfcustomizer.app.ACTION_STOP_PROCESSING"
    }

    private var ticker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "OCR processing",
                NotificationManager.IMPORTANCE_LOW
            )
            ch.description = "Shows OCR progress while the app runs in the background."
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(ch)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // Only flag the cancel. Stopping the service here dropped
            // foreground protection while the current page was still
            // being processed, so Android could kill the process before
            // the run wound down. The ticker stops the service once
            // ProcessState.running goes false.
            ProcessState.cancelRequested = true
            return START_NOT_STICKY
        }
        startForeground(NOTIF_ID, buildNotification())
        ticker?.interrupt()
        ticker = Thread {
            try {
                while (ProcessState.running && !Thread.currentThread().isInterrupted) {
                    updateNotification()
                    Thread.sleep(1000)
                    if (ProcessState.done) break
                }
            } catch (e: InterruptedException) {
                // Service is stopping.
            }
            stopSelf()
        }.also { it.start() }
        return START_NOT_STICKY
    }

    private fun buildNotification(): Notification {
        val stopIntent = PendingIntent.getService(
            this, 0,
            Intent(this, OcrForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("PDF Customizer — OCR running")
            .setContentText(ProcessState.statusText.ifBlank { "Processing…" })
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(openIntent)
            .setProgress(100, ProcessState.progress.coerceIn(0, 100), false)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_delete, "Stop", stopIntent)
            .build()
    }

    private fun updateNotification() {
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NOTIF_ID, buildNotification())
    }

    override fun onDestroy() {
        ticker?.interrupt()
        super.onDestroy()
    }
}
