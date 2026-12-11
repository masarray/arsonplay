package com.arsonplay.mixer

import kotlin.math.floor

internal fun visibleChannels(consoleWidth: Float, selectorWidth: Float, channelCount: Int): Int {
    val strip = 116f
    val pitch = strip + 6f
    return floor((consoleWidth - selectorWidth - strip) / pitch).toInt().coerceIn(1, channelCount)
}
