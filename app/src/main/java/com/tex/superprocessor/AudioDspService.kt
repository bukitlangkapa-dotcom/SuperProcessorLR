package com.tex.superprocessor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat

class AudioDspService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): AudioDspService = this@AudioDspService
    }

    private val binder = LocalBinder()
    private var wakeLock: PowerManager.WakeLock? = null
    var vuListener: ((Float, Float) -> Unit)? = null

    val engine: AudioDspEngine by lazy {
        AudioDspEngine { l, r -> vuListener?.invoke(l, r) }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val notification: Notification = NotificationCompat.Builder(this, "dsp_ch")
            .setContentTitle("Super Processor L/R aktif")
            .setContentText("Mengolah output audio sistem (berkas, YouTube, Facebook)")
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setOngoing(true)
            .build()
        startForeground(101, notification)

        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SuperProcessorLR::DSP")
        wakeLock?.acquire()
        engine.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        engine.stop()
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        super.onDestroy()
    }

    private fun createChannel() {
        val ch = NotificationChannel(
            "dsp_ch",
            "DSP Audio Service",
            NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }
}
