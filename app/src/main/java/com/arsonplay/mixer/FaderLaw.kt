package com.arsonplay.mixer

import kotlin.math.roundToInt

internal object FaderLaw {
    private val db = floatArrayOf(10f, 0f, -12f, -24f, -36f, -48f, -60f)
    private val stops = floatArrayOf(0f, .23f, .46f, .61f, .73f, .86f, 1f)

    val levelScale = db.map { mark -> scaleLabel(mark.toInt()) to position(mark, false) }
    val trimScale = (24 downTo -24 step 12).map { mark -> scaleLabel(mark) to position(mark.toFloat(), true) }

    private fun scaleLabel(value: Int): String = when {
        value > 0 -> "+$value"
        value < 0 -> "−${-value}"
        else -> "0"
    }

    fun position(value: Float, trim: Boolean): Float {
        if (trim) return (24f - value.coerceIn(-24f, 24f)) / 48f
        val bounded = value.coerceIn(-60f, 10f)
        val i = (1..db.lastIndex).first { bounded >= db[it] }
        return stops[i - 1] + (db[i - 1] - bounded) / (db[i - 1] - db[i]) * (stops[i] - stops[i - 1])
    }

    fun value(position: Float, trim: Boolean): Float {
        val bounded = position.coerceIn(0f, 1f)
        if (trim) return 24f - bounded * 48f
        val i = (1..stops.lastIndex).first { bounded <= stops[it] }
        val dbValue = db[i - 1] + (db[i] - db[i - 1]) * (bounded - stops[i - 1]) / (stops[i] - stops[i - 1])
        return (dbValue * 10).roundToInt() / 10f
    }
}
