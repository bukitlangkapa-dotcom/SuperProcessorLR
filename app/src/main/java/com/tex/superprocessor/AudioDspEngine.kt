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
    private var dp: DynamicsProcessing? = null
    private var visualizer: Visualizer? = null
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val eqBandCount = 6
    private val mbcBandCount = 3

    fun start(sessionId: Int = 0) {
        stop()
        val config = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            2,
            true, eqBandCount,
            true, mbcBandCount,
            false, 0,
            true
        ).build()

        dp = runCatching {
            DynamicsProcessing(0, sessionId, config).apply { enabled = true }
        }.getOrNull()

        visualizer = runCatching {
            Visualizer(sessionId).apply {
                captureSize = Visualizer.getCaptureSizeRange()[1].coerceAtMost(1024)
                setDataCaptureListener(
                    object : Visualizer.OnDataCaptureListener {
                        override fun onWaveFormDataCapture(
                            v: Visualizer?,
                            waveform: ByteArray?,
                            samplingRate: Int
                        ) {
                            if (waveform == null || waveform.isEmpty()) return
                            var sumL = 0.0
                            var sumR = 0.0
                            var count = 0
                            var i = 0
                            while (i + 1 < waveform.size) {
                                val sL = ((waveform[i].toInt() and 0xFF) - 128) / 128f
                                val sR = ((waveform[i + 1].toInt() and 0xFF) - 128) / 128f
                                sumL += sL * sL
                                sumR += sR * sR
                                count++
                                i += 2
                            }
                            if (count > 0) {
                                val rmsL = sqrt(sumL / count).toFloat()
                                val rmsR = sqrt(sumR / count).toFloat()
                                onVuUpdate(rmsToNorm(rmsL), rmsToNorm(rmsR), currentOutputRoute())
                            }
                        }

                        override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, rate: Int) = Unit
                    },
                    Visualizer.getMaxCaptureRate() / 2,
                    true,
                    false
                )
                enabled = true
            }
        }.getOrNull()
    }

    fun applyState(state: ProcessorState) {
        val processor = dp ?: return
        processor.enabled = !state.masterBypass
        if (state.masterBypass) return
        applyChannel(processor, 0, state.left)
        applyChannel(processor, 1, if (state.linkChannels) state.left else state.right)
    }

    private fun applyChannel(dp: DynamicsProcessing, ch: Int, s: ChannelState) {
        dp.setInputGainbyChannel(ch, if (s.gainEnabled) s.inputGainDb else 0f)

        val preEq = dp.getPreEqByChannelIndex(ch)
        preEq.isEnabled = true
        preEq.getBand(0).apply {
            isEnabled = s.filterEnabled
            cutoffFrequency = s.hpfFreqHz.coerceIn(20f, 400f)
            gain = if (s.filterEnabled && s.hpfFreqHz > 25f) -18f else 0f
        }
        preEq.getBand(1).apply {
            isEnabled = s.subEnabled
            cutoffFrequency = s.subFreqHz.coerceIn(30f, 120f)
            gain = if (s.subEnabled) s.subGainDb else 0f
        }
        preEq.getBand(2).apply {
            isEnabled = s.bassEnabled
            cutoffFrequency = s.bassFreqHz.coerceIn(80f, 280f)
            gain = if (s.bassEnabled) s.bassGainDb else 0f
        }
        preEq.getBand(3).apply {
            isEnabled = s.midEnabled
            cutoffFrequency = s.midFreqHz.coerceIn(350f, 4000f)
            gain = if (s.midEnabled) s.midGainDb else 0f
        }
        preEq.getBand(4).apply {
            isEnabled = s.highEnabled
            cutoffFrequency = s.highFreqHz.coerceIn(4500f, 16000f)
            gain = if (s.highEnabled) s.highGainDb else 0f
        }
        preEq.getBand(5).apply {
            isEnabled = s.filterEnabled
            cutoffFrequency = s.lpfFreqHz.coerceIn(80f, 20000f)
            gain = if (s.filterEnabled && s.lpfFreqHz < 16000f) -24f else 0f
        }
        dp.setPreEqByChannelIndex(ch, preEq)

        val mbc = dp.getMbcByChannelIndex(ch)
        mbc.isEnabled = s.dmsEnabled
        val cutoffs = floatArrayOf(220f, 3200f, 20000f)
        for (b in 0 until mbcBandCount) {
            mbc.getBand(b).apply {
                isEnabled = s.dmsEnabled
                cutoffFrequency = cutoffs[b]
                threshold = s.dmsThresholdDb
                ratio = s.dmsRatio
                postGain = if (s.dmsEnabled) s.dmsMakeupDb else 0f
                attackTime = s.dmsAttackMs
                releaseTime = s.dmsReleaseMs
                kneeWidth = 6f
                noiseGateThreshold = -70f
                expanderRatio = 1f
            }
        }
        dp.setMbcByChannelIndex(ch, mbc)

        val limiter = dp.getLimiterByChannelIndex(ch)
        limiter.apply {
            isEnabled = s.limiterEnabled
            threshold = s.limiterThresholdDb
            ratio = 20f
            attackTime = 1.5f
            releaseTime = 60f
            postGain = 0f
            linkGroup = if (s.limiterEnabled) ch else -1
        }
        dp.setLimiterByChannelIndex(ch, limiter)
    }

    private fun currentOutputRoute(): String {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return when {
            outputs.any {
                it.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                    it.type == AudioDeviceInfo.TYPE_USB_HEADSET
            } -> "USB DAC"
            outputs.any {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            } -> "Bluetooth"
            outputs.any {
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
            } -> "Headset Kabel"
            else -> "Speaker HP"
        }
    }

    private fun rmsToNorm(rms: Float): Float {
        val db = 20f * log10(max(abs(rms), 1e-4f))
        return ((db + 48f) / 48f).coerceIn(0f, 1f)
    }

    fun stop() {
        runCatching { visualizer?.release() }
        visualizer = null
        runCatching { dp?.release() }
        dp = null
    }
}
