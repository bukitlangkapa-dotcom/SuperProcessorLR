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
            svc.engine.applyState(state)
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
        webView.webViewClient = WebViewClient()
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
                runOnUiThread { dspService?.engine?.applyState(state) }
            }
        }, "AndroidDSP")

        webView.loadUrl("file:///android_asset/super-processor-lr.html")
        permLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
    }

    private fun applyJsonToState(json: String) {
        runCatching {
            val obj = JSONObject(json)
            state.linkChannels = obj.optBoolean("link", false)
            state.masterBypass = obj.optBoolean("bypass", false)
            listOf("L" to state.left, "R" to state.right).forEach { (key, ch) ->
                val s = obj.optJSONObject(key) ?: return@forEach
                ch.gainEnabled = s.optBoolean("gainOn", true)
                ch.inputGainDb = s.optDouble("gainDb", 0.0).toFloat()
                ch.filterEnabled = s.optBoolean("filterOn", true)
                ch.hpfFreqHz = s.optDouble("hpfHz", 25.0).toFloat()
                ch.lpfFreqHz = s.optDouble("lpfHz", 18500.0).toFloat()
                ch.subEnabled = s.optBoolean("subOn", true)
                ch.subFreqHz = s.optDouble("subHz", 55.0).toFloat()
                ch.subGainDb = s.optDouble("subDb", 0.0).toFloat()
                ch.bassEnabled = s.optBoolean("bassOn", true)
                ch.bassFreqHz = s.optDouble("bassHz", 140.0).toFloat()
                ch.bassGainDb = s.optDouble("bassDb", 0.0).toFloat()
                ch.midEnabled = s.optBoolean("midOn", true)
                ch.midFreqHz = s.optDouble("midHz", 1300.0).toFloat()
                ch.midGainDb = s.optDouble("midDb", 0.0).toFloat()
                ch.highEnabled = s.optBoolean("highOn", true)
                ch.highFreqHz = s.optDouble("highHz", 9000.0).toFloat()
                ch.highGainDb = s.optDouble("highDb", 0.0).toFloat()
                ch.dmsEnabled = s.optBoolean("dmsOn", true)
                ch.dmsThresholdDb = s.optDouble("dmsThresh", -16.0).toFloat()
                ch.dmsRatio = s.optDouble("dmsRatio", 3.0).toFloat()
                ch.dmsMakeupDb = s.optDouble("dmsMakeup", 2.0).toFloat()
                ch.limiterEnabled = s.optBoolean("limOn", true)
                ch.limiterThresholdDb = s.optDouble("limThresh", -1.0).toFloat()
            }
        }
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
