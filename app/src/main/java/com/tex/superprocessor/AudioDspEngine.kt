package com.tex.superprocessor

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Visualizer
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.sqrt

class AudioDspEngine(
    context: Context,
    private val onVuUpdate: (leftNorm: Float, rightNorm: Float, routeLabel: String) -> Unit
) {
    private val processors = mutableMapOf<Int, DynamicsProcessing>()
    private var visualizer: Visualizer? = null
    private var lastState: ProcessorState? = null
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val preEqBandCount = 6
    private val graphicEqBandCount = 10
    private val mbcBandCount = 3
    private val eqFrequencies = floatArrayOf(31f, 63f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)

    fun start(sessionId: Int = 0) {
        attachSession(sessionId, "global")
        startVisualizer(0)
    }

    fun attachSession(sessionId: Int, pkg: String? = null) {
        if (processors.containsKey(sessionId)) return
        val config = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            2,
            true, preEqBandCount,
            true, mbcBandCount,
            true, graphicEqBandCount,
            true
        ).setPreferredFrameDuration(40f).build()

        val dp = runCatching {
            DynamicsProcessing(1000, sessionId, config).apply { enabled = true }
        }.getOrNull() ?: return

        processors[sessionId] = dp
        lastState?.let { applyTo(dp, it) }
    }

    fun detachSession(sessionId: Int) {
        if (sessionId == 0) return
        processors.remove(sessionId)?.let { runCatching { it.release() } }
    }

    private fun startVisualizer(sessionId: Int) {
        runCatching { visualizer?.release() }
        visualizer = runCatching {
            Visualizer(sessionId).apply {
                captureSize = Visualizer.getCaptureSizeRange()[1].coerceAtMost(1024)
                setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(v: Visualizer?, waveform: ByteArray?, samplingRate: Int) {
                        if (waveform == null || waveform.isEmpty()) return
                        var sumL = 0.0; var sumR = 0.0; var count = 0; var i = 0
                        while (i + 1 < waveform.size) {
                            val sL = ((waveform[i].toInt() and 0xFF) - 128) / 128f
                            val sR = ((waveform[i + 1].toInt() and 0xFF) - 128) / 128f
                            sumL += sL * sL; sumR += sR * sR; count++; i += 2
                        }
                        if (count > 0) {
                            onVuUpdate(
                                rmsToNorm(sqrt(sumL / count).toFloat()),
                                rmsToNorm(sqrt(sumR / count).toFloat()),
                                currentOutputRoute()
                            )
                        }
                    }
                    override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, rate: Int) = Unit
                }, Visualizer.getMaxCaptureRate() / 2, true, false)
                enabled = true
            }
        }.getOrNull()
    }

    fun applyState(state: ProcessorState) {
        lastState = state
        processors.values.forEach { applyTo(it, state) }
    }

    private fun applyTo(processor: DynamicsProcessing, state: ProcessorState) {
        runCatching {
            processor.enabled = !state.masterBypass
            if (state.masterBypass) return
            applyChannel(processor, 0, state.left)
            applyChannel(processor, 1, if (state.linkChannels) state.left else state.right)
        }
    }

    private fun applyChannel(dp: DynamicsProcessing, ch: Int, s: ChannelState) {
        dp.setInputGainbyChannel(ch, if (s.mute) -96f else s.gainDb.coerceIn(-24f, 15f))

        // PreEQ mati neng device iki, kabeh dipindah PostEQ
        val preEq = dp.getPreEqByChannelIndex(ch)
        preEq.isEnabled = false
        dp.setPreEqByChannelIndex(ch, preEq)

        val postEq = dp.getPostEqByChannelIndex(ch)
        postEq.isEnabled = s.eqEnabled || s.filterEnabled || s.subEnabled || s.midEnabled
        for (band in eqFrequencies.indices) {
            val freq = eqFrequencies[band]
            var g = 0f
            if (s.eqEnabled && s.eqBandEnabled.getOrElse(band) { true }) {
                g += s.eqGainsDb.getOrElse(band) { 0f }.coerceIn(-12f, 12f)
            }
            if (s.subEnabled) {
                val d = abs(log2(freq / s.subFreqHz.coerceIn(35f, 220f)))
                g += (s.subBoostDb + s.subDriveDb).coerceIn(-6f, 24f) * max(0f, 1f - d / 1.5f)
            }
            if (s.midEnabled) {
                val d = abs(log2(freq / s.midFreqHz.coerceIn(150f, 8000f)))
                val width = (1.5f / s.midQ.coerceIn(0.3f, 8f)).coerceIn(0.3f, 3f)
                g += s.midGainDb.coerceIn(-12f, 12f) * max(0f, 1f - d / width)
            }
            if (s.filterEnabled && s.hpfHz > 20f && freq < s.hpfHz) {
                g -= (24f * log2(s.hpfHz / freq)).coerceAtMost(36f)
            }
            if (s.filterEnabled && s.lpfHz < 20000f && freq > s.lpfHz) {
                g -= (24f * log2(freq / s.lpfHz)).coerceAtMost(36f)
            }
            postEq.getBand(band).apply {
                isEnabled = true
                cutoffFrequency = freq
                gain = g.coerceIn(-36f, 24f)
            }
        }
        dp.setPostEqByChannelIndex(ch, postEq)

        val mbc = dp.getMbcByChannelIndex(ch)
        mbc.isEnabled = s.compEnabled
        val cutoffs = floatArrayOf(220f, 3200f, 20000f)
        for (b in 0 until mbcBandCount) {
            mbc.getBand(b).apply {
                isEnabled = s.compEnabled
                cutoffFrequency = cutoffs[b]
                threshold = s.compThresholdDb.coerceIn(-40f, 0f)
                ratio = s.compRatio.coerceIn(1f, 12f)
                postGain = 0f; attackTime = 8f; releaseTime = 120f
                kneeWidth = 6f; noiseGateThreshold = -70f; expanderRatio = 1f
            }
        }
        dp.setMbcByChannelIndex(ch, mbc)

        val limiter = dp.getLimiterByChannelIndex(ch)
        limiter.apply {
            isEnabled = s.limiterEnabled
            threshold = s.limiterThresholdDb.coerceIn(-24f, 0f)
            ratio = 20f; attackTime = 1.5f
            releaseTime = s.limiterReleaseMs.coerceIn(10f, 500f)
            postGain = s.limiterDriveDb.coerceIn(-12f, 18f)
            linkGroup = if (s.limiterEnabled) ch else -1
        }
        dp.setLimiterByChannelIndex(ch, limiter)
    }

    private fun currentOutputRoute(): String {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return when {
            outputs.any { it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET } -> "USB DAC"
            outputs.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET } -> "Bluetooth"
            outputs.any { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES } -> "Headset Kabel"
            else -> "Speaker HP"
        }
    }

    private fun rmsToNorm(rms: Float): Float {
        val db = 20f * log10(max(abs(rms), 1e-4f))
        return ((db + 48f) / 48f).coerceIn(0f, 1f)
    }

    fun stop() {
        runCatching { visualizer?.release() }; visualizer = null
        processors.values.forEach { runCatching { it.release() } }
        processors.clear()
    }
}
