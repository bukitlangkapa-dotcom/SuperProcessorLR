package com.tex.superprocessor

data class ChannelState(
    var gainEnabled: Boolean = true,
    var inputGainDb: Float = 0f,
    var filterEnabled: Boolean = true,
    var hpfFreqHz: Float = 25f,
    var lpfFreqHz: Float = 18500f,
    var subEnabled: Boolean = true,
    var subFreqHz: Float = 55f,
    var subGainDb: Float = 0f,
    var bassEnabled: Boolean = true,
    var bassFreqHz: Float = 140f,
    var bassGainDb: Float = 0f,
    var midEnabled: Boolean = true,
    var midFreqHz: Float = 1300f,
    var midGainDb: Float = 0f,
    var highEnabled: Boolean = true,
    var highFreqHz: Float = 9000f,
    var highGainDb: Float = 0f,
    var dmsEnabled: Boolean = true,
    var dmsThresholdDb: Float = -16f,
    var dmsRatio: Float = 3.0f,
    var dmsMakeupDb: Float = 2.0f,
    var dmsAttackMs: Float = 8f,
    var dmsReleaseMs: Float = 120f,
    var limiterEnabled: Boolean = true,
    var limiterThresholdDb: Float = -1.0f
)

data class ProcessorState(
    var masterBypass: Boolean = false,
    var linkChannels: Boolean = false,
    val left: ChannelState = ChannelState(),
    val right: ChannelState = ChannelState()
)
