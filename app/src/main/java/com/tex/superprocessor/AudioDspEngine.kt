package com.tex.superprocessor

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Visualizer
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

class AudioDspEngine(
    context: Context,
    private val onVuUpdate: (leftNorm: Float, rightNorm: Float, routeLabel: String) -> Unit
) {
    // Kipas cilik gawe saben session, dudu siji tok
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
            // Priority 1000 ben ora kalah Dolby Tecno
            DynamicsProcessing(1000, sessionId, config).apply { enabled = true }
        }.getOrNull() ?: return

        processors[sessionId] = dp
        // Session anyar langsung diwenehi setting EQ sing saiki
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
        // Kabeh kipas cilik diupdate bareng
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

        val preEq = dp.getPreEqByChannelIndex(ch)
        preEq.isEnabled = true
        preEq.getBand(0).apply {
            isEnabled = s.filterEnabled
            cutoffFrequency = s.hpfHz.coerceIn(20f, 4000f)
            gain = if (s.filterEnabled && s.hpfHz > 20f) -18f else 0f
        }
        preEq.getBand(1).apply {
            isEnabled = s.subEnabled
            cutoffFrequency = s.subFreqHz.coerceIn(35f, 220f)
            gain = if (s.subEnabled) (s.subBoostDb + s.subDriveDb).coerceIn(-6f, 24f) else 0f
        }
        preEq.getBand(2).apply {
            isEnabled = s.filterEnabled
            cutoffFrequency = (s.hpfHz * 0.5f).coerceIn(20f, 4000f)
            gain = if (s.filterEnabled && s.hpfHz > 20f) -24f else 0f
        }
        preEq.getBand(3).apply {
            isEnabled = s.midEnabled
            cutoffFrequency = s.midFreqHz.coerceIn(150f, 8000f)
            gain = if (s.midEnabled) s.midGainDb.coerceIn(-12f, 12f) else 0f
        }
        preEq.getBand(4).apply {
            isEnabled = s.filterEnabled
            cutoffFrequency = (s.lpfHz * 2f).coerceIn(60f, 20000f)
            gain = if (s.filterEnabled && s.lpfHz < 20000f) -24f else 0f
        }
        preEq.getBand(5).apply {
            isEnabled = s.filterEnabled
            cutoffFrequency = s.lpfHz.coerceIn(60f, 20000f)
            gain = if (s.filterEnabled && s.lpfHz < 20000f) -24f else 0f
        }
        dp.setPreEqByChannelIndex(ch, preEq)

        val postEq = dp.getPostEqByChannelIndex(ch)
        postEq.isEnabled = s.eqEnabled
        for (band in eqFrequencies.indices) {
            postEq.getBand(band).apply {
                isEnabled = s.eqEnabled && s.eqBandEnabled.getOrElse(band) { true }
                cutoffFrequency = eqFrequencies[band]
                gain = if (isEnabled) s.eqGainsDb.getOrElse(band) { 0f }.coerceIn(-12f, 12f) else 0f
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
