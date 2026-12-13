package com.arsonplay.mixer

import java.util.Locale

internal enum class FxValueUnit(
    val symbol: String,
    val decimals: Int,
    private val scale: Float = 1f,
    private val offset: Float = 0f
) {
    TIME("ms", 0),
    DECAY("s", 2, 5f, .25f),
    DEPTH("ms", 1),
    PERCENT("%", 0, 100f),
    BPM("BPM", 0),
    DB("dB", 1),
    SECONDS("s", 1),
    ANGLE("°", 0),
    PRECISE_ANGLE("°", 1),
    METERS("m", 1);

    fun number(value: Float): String =
        String.format(Locale.US, "%.${decimals}f", value * scale + offset)

    fun text(value: Float): String = number(value) + if (this == PERCENT || this == ANGLE || this == PRECISE_ANGLE) symbol else " $symbol"

    fun parse(raw: String, low: Float, high: Float): Float? {
        val input = raw.trim().replace(',', '.')
        val digits = if (low < 0f) input.removePrefix("-") else input
        if (digits.isEmpty() || digits.any { it !in '0'..'9' && it != '.' }) return null
        val dot = input.indexOf('.')
        if (dot >= 0 && (decimals == 0 || input.length - dot - 1 > decimals)) return null
        val display = input.toFloatOrNull() ?: return null
        if (!display.isFinite() || display !in number(low).toFloat()..number(high).toFloat()) return null
        return ((display - offset) / scale).coerceIn(low, high)
    }
}
