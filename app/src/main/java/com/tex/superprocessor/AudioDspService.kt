package com.tex.superprocessor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.audiofx.AudioEffect
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import kotlin.concurrent.thread

class AudioDspService : Service() {
    private val binder = LocalBinder()
    private var wakeLock: PowerManager.WakeLock? = null
    lateinit var engine: AudioDspEngine private set
    var onVuListener: ((Float, Float, String) -> Unit)? = null

    private val handler = Handler(Looper.getMainLooper())
    private var scanning = false

    inner class LocalBinder : Binder() {
        fun getService(): AudioDspService = this@AudioDspService
    }

    private val sessionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val sessionId = intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, 0)
            val pkg = intent.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME)
            if (sessionId == 0 || pkg == packageName) return
            when (intent.action) {
                AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION ->
                    engine.attachSession(sessionId, pkg)
                AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION ->
                    engine.detachSession(sessionId)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK, "SuperProcessor::DspWakeLock"
        ).apply { acquire(10 * 60 * 60 * 1000L) }

        startForeground(101, buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)

        engine = AudioDspEngine(this) { l, r, route ->
            onVuListener?.invoke(l, r, route)
        }
        engine.start(0)

        val filter = IntentFilter().apply {
            addAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
            addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
        }
        registerReceiver(sessionReceiver, filter, RECEIVER_EXPORTED)

        scanning = true
        scheduleScan()
    }

    private fun scheduleScan() {
        if (!scanning) return
        handler.postDelayed({
            scanHiddenSessions()
            scheduleScan()
        }, 2000)
    }

    // Golek session YouTube/TikTok sing didhelikake.
    // Mung mlaku nek izin DUMP wes diwenehi lewat Shizuku/ADB.
    // Nek durung, meneng ae ora crash.
    private fun scanHiddenSessions() {
        thread {
            runCatching {
                val process = Runtime.getRuntime().exec(arrayOf("dumpsys", "audio"))
                val text = process.inputStream.bufferedReader().readText()
                process.waitFor()
                if (text.isBlank()) return@runCatching

                val regex = Regex("""sessionId[:=\s]+(\d+)""", RegexOption.IGNORE_CASE)
                val ids = regex.findAll(text)
                    .mapNotNull { it.groupValues[1].toIntOrNull() }
                    .filter { it > 0 }
                    .toSet()

                handler.post {
                    ids.forEach { engine.attachSession(it, "scan") }
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        scanning = false
        handler.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(sessionReceiver) }
        engine.stop()
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val channelId = "super_processor_dsp"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(channelId, "Super Processor DSP",
                NotificationManager.IMPORTANCE_LOW)
        )
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("Super Processor L/R Aktif")
            .setContentText("Kipas global: kabeh suoro diproses")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
    }
}
