package com.tex.superprocessor

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject

class MainActivity : AppCompatActivity() {
    private lateinit var webView: WebView
    private var dspService: AudioDspService? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private val state = ProcessorState()
    private var nativeDspActive = true

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { startAndBindDsp() }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        fileCallback?.onReceiveValue(uris)
        fileCallback = null
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val svc = (service as AudioDspService.LocalBinder).getService()
            dspService = svc
            applyNativeState()
            svc.onDspStatusListener = { status ->
                runOnUiThread { updateDspStatus(status) }
            }
            updateDspStatus(svc.engine.processingMode)
            svc.onVuListener = { l, r, route ->
                val safeRoute = JSONObject.quote(route)
                runOnUiThread {
                    webView.evaluateJavascript("window.onAndroidVu($l, $r, $safeRoute);", null)
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            dspService = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this)
        setContentView(webView)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                val status = dspService?.engine?.processingMode ?: return
                updateDspStatus(status)
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                wv: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                params: FileChooserParams?
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                val intent = params?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                    type = "audio/*"
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
                fileChooserLauncher.launch(intent)
                return true
            }
        }

        webView.addJavascriptInterface(object {
            @JavascriptInterface
            fun syncFromHtml(json: String) {
                applyJsonToState(json)
                runOnUiThread { applyNativeState() }
            }

            @JavascriptInterface
            fun setNativeDspMode(active: Boolean) {
                runOnUiThread {
                    nativeDspActive = active
                    applyNativeState()
                }
            }

            @JavascriptInterface
            fun openYouTubeVideo(videoId: String): Boolean {
                if (!videoId.matches(Regex("[A-Za-z0-9_-]{11}"))) return false
                runOnUiThread {
                    startActivity(
                        Intent(this@MainActivity, YouTubeBrowserActivity::class.java)
                            .putExtra(YouTubeBrowserActivity.EXTRA_VIDEO_ID, videoId)
                    )
                }
                return true
            }
        }, "AndroidDSP")

        webView.loadUrl("file:///android_asset/super-processor-lr.html")
        permLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
    }

    private fun updateDspStatus(status: String) {
        if (!::webView.isInitialized) return
        webView.evaluateJavascript(
            "window.onAndroidDspStatus(${JSONObject.quote(status)});",
            null
        )
    }

    private fun applyJsonToState(json: String) {
        try {
            val obj = JSONObject(json)
            state.linkChannels = obj.optBoolean("link", false)
            state.masterBypass = obj.optBoolean("bypass", false)
            listOf("L" to state.left, "R" to state.right).forEach { (key, ch) ->
                val s = obj.optJSONObject(key) ?: return@forEach
                ch.mute = s.optBoolean("mute", false)
                ch.invert = s.optBoolean("invert", false)
                ch.gainDb = s.optDouble("gain", 0.0).toFloat()
                ch.mainLevelDb = s.optDouble("mainLevel", 0.0).toFloat()
                ch.delayEnabled = s.optBoolean("delayOn", true)
                ch.delayMs = s.optDouble("delayMs", 0.0).toFloat()
                ch.filterEnabled = s.optBoolean("filterOn", true)
                ch.hpfHz = s.optDouble("hpf", 20.0).toFloat()
                ch.lpfHz = s.optDouble("lpf", 20000.0).toFloat()
                ch.gateEnabled = s.optBoolean("gateOn", true)
                ch.gateThresholdDb = s.optDouble("gateThresh", -70.0).toFloat()
                ch.subEnabled = s.optBoolean("subOn", false)
                ch.subFreqHz = s.optDouble("subFreq", 95.0).toFloat()
                ch.subBoostDb = s.optDouble("subBoost", 0.0).toFloat()
                ch.subLevelDb = s.optDouble("subLevel", 0.0).toFloat()
                ch.subDriveDb = s.optDouble("subDrive", 0.0).toFloat()
                ch.subInvert = s.optBoolean("subInvert", false)
                ch.midEnabled = s.optBoolean("midOn", true)
                ch.midFreqHz = s.optDouble("midFreq", 1200.0).toFloat()
                ch.midGainDb = s.optDouble("midGain", 0.0).toFloat()
                ch.midQ = s.optDouble("midQ", 1.2).toFloat()
                ch.compEnabled = s.optBoolean("compOn", true)
                ch.compThresholdDb = s.optDouble("compThresh", -12.0).toFloat()
                ch.compRatio = s.optDouble("compRatio", 3.0).toFloat()
                ch.compAttackMs = s.optDouble("compAttack", 15.0).toFloat()
                ch.compReleaseMs = s.optDouble("compRelease", 160.0).toFloat()
                ch.saturatorEnabled = s.optBoolean("saturatorOn", true)
                ch.saturatorDriveDb = s.optDouble("saturatorDrive", 0.0).toFloat()
                ch.exciterEnabled = s.optBoolean("exciterOn", true)
                ch.exciterFreqHz = s.optDouble("exciterFreq", 4500.0).toFloat()
                ch.exciterGainDb = s.optDouble("exciterGain", 0.0).toFloat()
                ch.limiterEnabled = s.optBoolean("limOn", true)
                ch.limiterDriveDb = s.optDouble("limitDrive", 0.0).toFloat()
                ch.limiterThresholdDb = s.optDouble("limitThresh", -1.0).toFloat()
                ch.limiterReleaseMs = s.optDouble("limitRelease", 80.0).toFloat()
                ch.eqEnabled = s.optBoolean("eqOn", true)
                ch.eqBandEnabled = jsonBooleanArray(s.optJSONArray("eqBandOn"), 10, true)
                ch.eqGainsDb = jsonFloatArray(s.optJSONArray("eq"), 10)
                ch.normalized()
            }
        } catch (error: Exception) {
            android.util.Log.e("MainActivity", "Invalid processor state from UI", error)
        }
    }

    private fun jsonFloatArray(array: org.json.JSONArray?, size: Int): FloatArray =
        FloatArray(size) { index -> array?.optDouble(index, 0.0)?.toFloat() ?: 0f }

    private fun jsonBooleanArray(array: org.json.JSONArray?, size: Int, default: Boolean): BooleanArray =
        BooleanArray(size) { index -> array?.optBoolean(index, default) ?: default }

    private fun applyNativeState() {
        val nativeState = state.copy(masterBypass = state.masterBypass || !nativeDspActive)
        dspService?.engine?.applyState(nativeState)
    }

    private fun startAndBindDsp() {
        val intent = Intent(this, AudioDspService::class.java)
        startForegroundService(intent)
        bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    override fun onDestroy() {
        webView.destroy()
        runCatching { unbindService(connection) }
        super.onDestroy()
    }
}
