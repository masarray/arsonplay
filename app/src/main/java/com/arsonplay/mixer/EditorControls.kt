package com.arsonplay.mixer

import kotlin.math.roundToInt

internal data class Control(val label: String, val min: Float, val max: Float, val initial: Float, val thumb: String, val unit: String, val referencePosition: Float) {
    fun constrain(value: Float): Float = if (value.isFinite()) value.coerceIn(min, max) else initial
    fun position(value: Float): Float {
        val v = constrain(value)
        return if (v >= initial) (max - v) / (max - initial) * referencePosition
        else referencePosition + (initial - v) / (initial - min) * (1f - referencePosition)
    }

    fun valueAt(position: Float): Float {
        val p = position.coerceIn(0f, 1f)
        return if (p <= referencePosition) max - p / referencePosition * (max - initial)
        else initial - (p - referencePosition) / (1f - referencePosition) * (initial - min)
    }
    fun text(value: Float): String = when (unit) {
        ":1" -> String.format(java.util.Locale.US, "%.1f:1", value)
        "Q" -> String.format(java.util.Locale.US, "Q %.1f", value)
        else -> "${value.roundToInt()} $unit"
    }
}

internal val compressorControls = listOf(
    Control("THRESH", -90f, 0f, -34f, "amber_gold", "dB", (255f - 108f) / 245f),
    Control("RATIO", 1f, 12f, 2f, "amethyst_purple", ":1", (191f - 108f) / 245f),
    Control("ATTACK", 1f, 100f, 13f, "sapphire_blue", "ms", (209f - 108f) / 245f),
    Control("RELEASE", 10f, 1000f, 120f, "teal_cyan", "ms", (241f - 108f) / 245f),
    Control("MAKEUP", 0f, 24f, 3f, "rose_pink", "dB", (177f - 108f) / 245f)
)
internal val gateControls = listOf(
    Control("THRESH", -90f, 0f, -56f, "amber_gold", "dB", (239f - 108f) / 245f),
    Control("DEPTH", 0f, 80f, 31f, "emerald_green", "dB", (192f - 108f) / 245f),
    Control("ATTACK", 1f, 100f, 18f, "sapphire_blue", "ms", (209f - 108f) / 245f),
    Control("RELEASE", 10f, 1000f, 470f, "teal_cyan", "ms", (250f - 108f) / 245f),
    Control("HOLD", 0f, 500f, 40f, "amethyst_purple", "ms", (177f - 108f) / 245f)
)
