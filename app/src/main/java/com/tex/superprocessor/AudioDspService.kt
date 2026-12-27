package com.tex.superprocessor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Handler
import android.os.Looper
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat

class AudioDspService : Service() {
    private val binder = LocalBinder()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var destroying = false
    private var recoveryScheduled = false
    private var lastRecoveryAt = 0L
    private var wakeLock: PowerManager.WakeLock? = null
    lateinit var engine: AudioDspEngine
        private set

    var onVuListener: ((Float, Float, String) -> Unit)? = null
    var onDspStatusListener: ((String) -> Unit)? = null
    private val recoverDsp = Runnable {
        recoveryScheduled = false
        if (destroying) return@Runnable
        lastRecoveryAt = SystemClock.elapsedRealtime()
        engine.start(0)
        onDspStatusListener?.invoke(engine.processingMode)
        if (!engine.hasActiveControl) scheduleDspRecovery()
    }

    inner class LocalBinder : Binder() {
        fun getService(): AudioDspService = this@AudioDspService
    }

    override fun onCreate() {
        super.onCreate()
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "SuperProcessor::DspWakeLock"
        ).apply { acquire() }

        startForeground(101, buildNotification())
        engine = AudioDspEngine(this) { l, r, route ->
            onVuListener?.invoke(l, r, route)
        }
        engine.onControlStatusChanged = { hasControl ->
            onDspStatusListener?.invoke(engine.processingMode)
            if (hasControl) {
                mainHandler.removeCallbacks(recoverDsp)
                recoveryScheduled = false
            } else {
                scheduleDspRecovery()
            }
        }
        engine.start(0)
        if (!engine.hasActiveControl) scheduleDspRecovery()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        destroying = true
        mainHandler.removeCallbacksAndMessages(null)
        engine.stop()
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        super.onDestroy()
    }

    private fun scheduleDspRecovery() {
        if (destroying || recoveryScheduled) return
        val elapsed = SystemClock.elapsedRealtime() - lastRecoveryAt
        val delayMs = (2_000L - elapsed).coerceAtLeast(500L)
        recoveryScheduled = true
        mainHandler.postDelayed(recoverDsp, delayMs)
    }

    private fun buildNotification(): Notification {
        val channelId = "super_processor_dsp"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(channelId, "Super Processor DSP", NotificationManager.IMPORTANCE_LOW)
        )
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("Super Processor L/R Aktif")
            .setContentText("Memproses audio keluaran ke Headset / Bluetooth / USB DAC")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
    }
}
