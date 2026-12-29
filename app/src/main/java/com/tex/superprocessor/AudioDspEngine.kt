package com.tex.superprocessor

import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Visualizer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class AudioDspEngine(private val onVuUpdate: (Float, Float) -> Unit) {

    companion object {
        val EQ_FREQS = floatArrayOf(
            31f, 62f, 125f, 250f, 500f,
            1000f, 2000f, 4000f, 8000f, 16000f
        )
    }

    private var dp: DynamicsProcessing? = null
    private var visualizer: Visualizer? = null

    var masterEnabled = true
    var linkMode = false
    var muteL = false
    var muteR = false
    var eqEnabled = true
    var subEnabled = true
    var filterEnabled = true
    var limiterEnabled = true

    val eqL = FloatArray(10) { 0f }
    val eqR = FloatArray(10) { 0f }

    var subFreqL = 90f
    var subGainL = 0f
    var subFreqR = 90f
    var subGainR = 0f

    var hpfL = 25f
    var lpfL = 20000f
    var hpfR = 25f
    var lpfR = 20000f

    var gainDbL = 0f
    var gainDbR = 0f
    var limiterThresholdDb = -3.0f

    fun start() {
        stop()
        val config = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            2,
            true, 10,
            false, 0,
            true, 10,
            true
        )
            .setPreferredFrameDuration(10.0f)
            .build()

        dp = DynamicsProcessing(0, 0, config).apply {
            enabled = masterEnabled
        }
        applyAll()
        startVisualizer()
    }

    private fun startVisualizer() {
        runCatching {
            val size = Visualizer.getCaptureSizeRange()[0].coerceAtLeast(128)
            visualizer = Visualizer(0).apply {
                captureSize = size
                setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(
                        vis: Visualizer?,
                        waveform: ByteArray?,
                        samplingRate: Int
                    ) {
                        if (waveform == null || waveform.isEmpty()) return
                        var peakL = 0f
                        var peakR = 0f
                        for (i in waveform.indices) {
                            val sample = abs((waveform[i].toInt() and 0xFF) - 128) / 128f
                            if (i % 2 == 0) {
                                if (sample > peakL) peakL = sample
                            } else {
                                if (sample > peakR) peakR = sample
                            }
                        }
                        val outL = if (muteL) 0f else min(1f, peakL * 1.4f)
                        val outR = if (muteR) 0f else min(1f, peakR * 1.4f)
                        onVuUpdate(outL, outR)
                    }

                    override fun onFftDataCapture(
                        vis: Visualizer?,
                        fft: ByteArray?,
                        samplingRate: Int
                    ) = Unit
                }, Visualizer.getMaxCaptureRate() / 2, true, false)
                enabled = true
            }
        }
    }

    fun applyAll() {
        val engine = dp ?: return
        engine.enabled = masterEnabled

        for (ch in 0..1) {
            val isLeft = ch == 0
            val useLeft = isLeft || linkMode
            val isMuted = if (isLeft) muteL else muteR
            val bands = if (useLeft) eqL else eqR
            val subFreq = if (useLeft) subFreqL else subFreqR
            val subGain = if (useLeft) subGainL else subGainR
            val hpf = if (useLeft) hpfL else hpfR
            val lpf = if (useLeft) lpfL else lpfR
            val chGain = if (isMuted) -60f else (if (useLeft) gainDbL else gainDbR)

            engine.setInputGainbyChannel(ch, chGain.coerceIn(-60f, 12f))

            val preEq = engine.getPreEqByChannelIndex(ch)
            preEq.isEnabled = eqEnabled
            for (i in 0 until 10) {
                val band = preEq.getBand(i)
                band.isEnabled = eqEnabled
                band.cutoffFrequency = EQ_FREQS[i]
                band.gain = bands[i].coerceIn(-15f, 15f)
                preEq.setBand(i, band)
            }
            engine.setPreEqByChannelIndex(ch, preEq)

            val postEq = engine.getPostEqByChannelIndex(ch)
            postEq.isEnabled = subEnabled || filterEnabled
            for (i in 0 until 10) {
                val freq = EQ_FREQS[i]
                var gain = 0f
                if (subEnabled && freq <= subFreq * 1.35f) {
                    gain += subGain
                }
                if (filterEnabled) {
                    if (freq < hpf) gain -= 18f
                    if (freq > lpf) gain -= 18f
                }
                val band = postEq.getBand(i)
                band.isEnabled = true
                band.cutoffFrequency = freq
                band.gain = gain.coerceIn(-24f, 15f)
                postEq.setBand(i, band)
            }
            engine.setPostEqByChannelIndex(ch, postEq)

            val limiter = engine.getLimiterByChannelIndex(ch)
            limiter.isEnabled = limiterEnabled
            limiter.threshold = max(-20f, min(0f, limiterThresholdDb))
            limiter.ratio = 10f
            limiter.attackTime = 2f
            limiter.releaseTime = 60f
            limiter.postGain = 0f
            engine.setLimiterByChannelIndex(ch, limiter)
        }
    }

    fun stop() {
        runCatching { visualizer?.enabled = false; visualizer?.release() }
        visualizer = null
        runCatching { dp?.enabled = false; dp?.release() }
        dp = null
    }
}
