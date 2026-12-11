package com.arsonplay.mixer

import kotlin.math.roundToInt

internal data class DeviceVolume(val index: Int, val minimum: Int, val maximum: Int, val fixed: Boolean) {
    val fraction: Float get() = if (maximum > minimum) {
        (index - minimum).toFloat().div(maximum - minimum).coerceIn(0f, 1f)
    } else 0f
    val percent: Int get() = (fraction * 100).roundToInt()
    val adjustable: Boolean get() = !fixed && maximum > minimum
    val faderPosition: Float get() = 1f - fraction

    fun at(fraction: Float): Int =
        minimum + (fraction.coerceIn(0f, 1f) * (maximum - minimum)).roundToInt()
}
