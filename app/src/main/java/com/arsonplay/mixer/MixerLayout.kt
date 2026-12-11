package com.arsonplay.mixer

import kotlin.math.floor

internal fun visibleChannels(consoleWidth: Float, selectorWidth: Float, channelCount: Int): Int {
    val strip = 116f
    val pitch = 114f
    return floor((consoleWidth - selectorWidth - strip) / pitch).toInt().coerceIn(1, channelCount)
}

internal fun mixerStripWidth(deckWidth: Float, start: Float, inputCount: Int): Float =
    ((deckWidth - start - 6f * inputCount) / (inputCount + 1)).coerceAtMost(138f)
