package com.tex.superprocessor

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Visualizer
import android.util.Log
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
    private val preEqBandCount = 6
    private val graphicEqBandCount = 10
    private val mbcBandCount = 3
    private val eqFrequencies = floatArrayOf(31f, 63f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)

    fun start(sessionId: Int = 0) {
        stop()
        val config = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            2,
            true, preEqBandCount,
            true, mbcBandCount,
            true, graphicEqBandCount,
            true
        ).build()

        dp = try {
            DynamicsProcessing(0, sessionId, config).apply { enabled = true }
        } catch (error: Exception) {
            Log.e("AudioDspEngine", "Could not attach app DSP to audio session $sessionId", error)
            null
        }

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
        dp.setInputGainbyChannel(
            ch,
            if (s.mute) -96f else (s.gainDb + s.mainLevelDb).coerceIn(-48f, 18f)
        )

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
            gain = if (s.subEnabled) (s.subBoostDb + s.subLevelDb).coerceIn(-24f, 18f) else 0f
        }
        preEq.getBand(2).apply {
            isEnabled = false
        }
        preEq.getBand(3).apply {
            isEnabled = s.midEnabled
            cutoffFrequency = s.midFreqHz.coerceIn(150f, 8000f)
            gain = if (s.midEnabled) s.midGainDb.coerceIn(-12f, 12f) else 0f
        }
        preEq.getBand(4).apply {
            isEnabled = false
        }
        preEq.getBand(5).apply {
            isEnabled = s.filterEnabled
            cutoffFrequency = s.lpfHz.coerceIn(60f, 20000f)
            gain = if (s.filterEnabled && s.lpfHz < 20000f) -24f else 0f
        }
        dp.setPreEqByChannelIndex(ch, preEq)

        val postEq = dp.getPostEqByChannelIndex(ch)
        postEq.isEnabled = s.eqEnabled || s.exciterEnabled
        for (band in eqFrequencies.indices) {
            postEq.getBand(band).apply {
                val eqBandOn = s.eqEnabled && s.eqBandEnabled.getOrElse(band) { true }
                val exciterBandOn = s.exciterEnabled && eqFrequencies[band] >= s.exciterFreqHz
                isEnabled = eqBandOn || exciterBandOn
                cutoffFrequency = eqFrequencies[band]
                val eqGain = if (eqBandOn) s.eqGainsDb.getOrElse(band) { 0f } else 0f
                val exciterBoost = if (exciterBandOn) {
                    s.exciterGainDb
                } else {
                    0f
                }
                gain = (eqGain + exciterBoost).coerceIn(-12f, 12f)
            }
        }
        dp.setPostEqByChannelIndex(ch, postEq)

        val mbc = dp.getMbcByChannelIndex(ch)
        val dynamicsEnabled = s.compEnabled || s.gateEnabled || s.subEnabled || s.saturatorEnabled
        mbc.isEnabled = dynamicsEnabled
        val cutoffs = floatArrayOf(220f, 3200f, 20000f)
        for (b in 0 until mbcBandCount) {
            mbc.getBand(b).apply {
                isEnabled = dynamicsEnabled
                cutoffFrequency = cutoffs[b]
                val drive = if (s.saturatorEnabled) s.saturatorDriveDb.coerceIn(0f, 18f) else 0f
                preGain = when {
                    b == 0 && s.subEnabled -> s.subDriveDb.coerceIn(0f, 18f)
                    s.saturatorEnabled -> drive
                    else -> 0f
                }
                threshold = if (s.compEnabled) s.compThresholdDb.coerceIn(-40f, 0f) else -24f
                ratio = when {
                    s.compEnabled -> s.compRatio.coerceIn(1f, 12f)
                    s.saturatorEnabled -> 2.5f
                    else -> 1f
                }
                postGain = 0f
                attackTime = s.compAttackMs.coerceIn(1f, 100f)
                releaseTime = s.compReleaseMs.coerceIn(20f, 600f)
                kneeWidth = 6f
                noiseGateThreshold = if (s.gateEnabled) s.gateThresholdDb.coerceIn(-120f, 0f) else -120f
                expanderRatio = 1f
            }
        }
        dp.setMbcByChannelIndex(ch, mbc)

        val limiter = dp.getLimiterByChannelIndex(ch)
        limiter.apply {
            isEnabled = s.limiterEnabled
            threshold = s.limiterThresholdDb.coerceIn(-24f, 0f)
            ratio = 20f
            attackTime = 1.5f
            releaseTime = s.limiterReleaseMs.coerceIn(10f, 500f)
            postGain = s.limiterDriveDb.coerceIn(-12f, 18f)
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
