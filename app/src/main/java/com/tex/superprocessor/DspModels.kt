package com.tex.superprocessor

private val eqFrequencies = floatArrayOf(31f, 63f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)

data class ChannelState(
    var mute: Boolean = false,
    var invert: Boolean = false,
    var gainDb: Float = 0f,
    var delayEnabled: Boolean = true,
    var delayMs: Float = 0f,
    var mainLevelDb: Float = 0f,
    var filterEnabled: Boolean = true,
    var hpfHz: Float = 20f,
    var lpfHz: Float = 20000f,
    var gateEnabled: Boolean = true,
    var gateThresholdDb: Float = -70f,
    var subEnabled: Boolean = false,
    var subFreqHz: Float = 95f,
    var subBoostDb: Float = 0f,
    var subLevelDb: Float = 0f,
    var subDriveDb: Float = 0f,
    var subInvert: Boolean = false,
    var midEnabled: Boolean = true,
    var midFreqHz: Float = 1200f,
    var midGainDb: Float = 0f,
    var midQ: Float = 1.2f,
    var compEnabled: Boolean = true,
    var compThresholdDb: Float = -12f,
    var compRatio: Float = 3f,
    var compAttackMs: Float = 15f,
    var compReleaseMs: Float = 160f,
    var saturatorEnabled: Boolean = true,
    var saturatorDriveDb: Float = 0f,
    var exciterEnabled: Boolean = true,
    var exciterFreqHz: Float = 4500f,
    var exciterGainDb: Float = 0f,
    var limiterEnabled: Boolean = true,
    var limiterDriveDb: Float = 0f,
    var limiterThresholdDb: Float = -1f,
    var limiterReleaseMs: Float = 80f,
    var eqEnabled: Boolean = true,
    var eqBandEnabled: BooleanArray = BooleanArray(10) { true },
    var eqGainsDb: FloatArray = FloatArray(eqFrequencies.size)
) {
    fun normalized(): ChannelState {
        eqBandEnabled = BooleanArray(eqFrequencies.size) { eqBandEnabled.getOrElse(it) { true } }
        eqGainsDb = FloatArray(eqFrequencies.size) { eqGainsDb.getOrElse(it) { 0f } }
        return this
    }
}

data class ProcessorState(
    var masterBypass: Boolean = false,
    var linkChannels: Boolean = false,
    val left: ChannelState = ChannelState(),
    val right: ChannelState = ChannelState()
)
