package com.tex.superprocessor

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var dspService: AudioDspService? = null

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val s = (service as AudioDspService.LocalBinder).getService()
            dspService = s
            s.vuListener = { l, r ->
                runOnUiThread {
                    webView.evaluateJavascript("window.onAndroidVu && window.onAndroidVu($l, $r);", null)
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            dspService = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestAudioPermissions()

        val svcIntent = Intent(this, AudioDspService::class.java)
        ContextCompat.startForegroundService(this, svcIntent)
        bindService(svcIntent, conn, Context.BIND_AUTO_CREATE)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            addJavascriptInterface(DspBridge(), "AndroidDSP")
            loadUrl("file:///android_asset/index.html")
        }
        setContentView(webView)
    }

    private fun requestAudioPermissions() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 10)
        }
    }

    inner class DspBridge {
        @JavascriptInterface
        fun setMaster(enabled: Boolean) {
            dspService?.engine?.apply { masterEnabled = enabled; applyAll() }
        }

        @JavascriptInterface
        fun setLink(enabled: Boolean) {
            dspService?.engine?.apply { linkMode = enabled; applyAll() }
        }

        @JavascriptInterface
        fun setMute(ch: String, muted: Boolean) {
            val e = dspService?.engine ?: return
            if (ch == "L") e.muteL = muted else e.muteR = muted
            e.applyAll()
        }

        @JavascriptInterface
        fun setToggle(module: String, enabled: Boolean) {
            val e = dspService?.engine ?: return
            when (module) {
                "eq" -> e.eqEnabled = enabled
                "sub" -> e.subEnabled = enabled
                "filter" -> e.filterEnabled = enabled
                "limiter" -> e.limiterEnabled = enabled
            }
            e.applyAll()
        }

        @JavascriptInterface
        fun setEq(ch: String, idx: Int, gainDb: Float) {
            val e = dspService?.engine ?: return
            if (idx !in 0..9) return
            if (ch == "L") e.eqL[idx] = gainDb else e.eqR[idx] = gainDb
            e.applyAll()
        }

        @JavascriptInterface
        fun setChannelParams(
            ch: String,
            gainDb: Float,
            subFreq: Float,
            subGain: Float,
            hpf: Float,
            lpf: Float
        ) {
            val e = dspService?.engine ?: return
            if (ch == "L") {
                e.gainDbL = gainDb
                e.subFreqL = subFreq
                e.subGainL = subGain
                e.hpfL = hpf
                e.lpfL = lpf
            } else {
                e.gainDbR = gainDb
                e.subFreqR = subFreq
                e.subGainR = subGain
                e.hpfR = hpf
                e.lpfR = lpf
            }
            e.applyAll()
        }

        @JavascriptInterface
        fun setLimiter(thresholdDb: Float) {
            dspService?.engine?.apply {
                limiterThresholdDb = thresholdDb
                applyAll()
            }
        }
    }

    override fun onDestroy() {
        runCatching { unbindService(conn) }
        super.onDestroy()
    }
}
