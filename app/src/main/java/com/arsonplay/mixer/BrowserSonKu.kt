package com.arsonplay.mixer

import org.json.JSONArray
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10

internal enum class SonKuDial(val title: String, val low: Float, val high: Float, val unit: FxValueUnit) {
    REVOLUTION("REVOLUTION", .5f, 120f, FxValueUnit.SECONDS),
    SPREAD("SPEAKER ANGLE", 0f, 180f, FxValueUnit.ANGLE),
    YAW("HEAD YAW", -180f, 180f, FxValueUnit.ANGLE),
    GAIN("OUTPUT GAIN", -24f, 12f, FxValueUnit.DB),
    DISTANCE("DISTANCE", 1f, 10f, FxValueUnit.METERS),
    ELEVATION("ELEVATION", -40f, 60f, FxValueUnit.PRECISE_ANGLE),
    EAR_ALIGN("EAR ALIGN", -30f, 20f, FxValueUnit.PRECISE_ANGLE),
    REFLECTIONS("REFLECTIONS", 0f, 1f, FxValueUnit.PERCENT),
    REVERB("REVERB", 0f, 1f, FxValueUnit.PERCENT)
}

internal class BrowserSonKu {
    private val values = presets.first().second.copyOf()
    private val published = FloatArray(values.size) { Float.NaN }
    private val labels = Array(SonKuDial.entries.size) { "" }
    val orbit get() = values[9] == 1f
    val clockwise get() = values[10] == 1f
    val stageAngle get() = values[13]
    val room get() = values[11].toInt()
    val preset get() = presets.firstOrNull { values.contentEquals(it.second) }?.first ?: "CUSTOM"

    init { updateLabels() }

    operator fun get(dial: SonKuDial) = values[dial.ordinal]
    fun label(dial: SonKuDial) = labels[dial.ordinal]
    fun min(dial: SonKuDial) = when (dial) {
        SonKuDial.ELEVATION -> maxOf(dial.low, -40f - get(SonKuDial.EAR_ALIGN),
            ceil(10 * (degrees(-.95f) + .001f)) / 10f)
        SonKuDial.EAR_ALIGN -> maxOf(dial.low, -40f - get(SonKuDial.ELEVATION))
        else -> dial.low
    }
    fun max(dial: SonKuDial) = when (dial) {
        SonKuDial.DISTANCE -> roomDistances[room]
        SonKuDial.ELEVATION -> minOf(dial.high, 60f - get(SonKuDial.EAR_ALIGN),
            floor(10 * (degrees(roomHeights[room] - 1.95f) - .001f)) / 10f,
            floor(10 * (Math.toDegrees(acos(.7 / get(SonKuDial.DISTANCE))).toFloat() - .001f)) / 10f)
        SonKuDial.EAR_ALIGN -> minOf(dial.high, 60f - get(SonKuDial.ELEVATION))
        else -> dial.high
    }

    fun set(dial: SonKuDial, next: Float): Boolean {
        val before = get(dial)
        values[dial.ordinal] = next.coerceIn(min(dial), max(dial))
        if (before == get(dial)) return false
        settlePlacement()
        updateLabels()
        return true
    }

    fun toggleOrbit() { values[9] = 1f - values[9] }
    fun place(angle: Float) { values[13] = angle.coerceIn(-180f, 180f); values[9] = 0f }
    fun reverse() { values[10] = 1f - values[10] }
    fun selectRoom(room: Int) {
        values[11] = room.coerceIn(roomNames.indices).toFloat()
        settlePlacement()
        updateLabels()
    }

    fun selectPreset(index: Int) { presets[index].second.copyInto(values); updateLabels() }
    fun publish() {
        if (values.contentEquals(published)) return
        NativeAudio.setBrowserSonKuControls(values)
        values.copyInto(published)
    }
    fun encode() = JSONArray(values.toList())

    fun restore(saved: JSONArray?) {
        selectPreset(0)
        if (saved == null) return
        for (dial in SonKuDial.entries) {
            val fallback = get(dial)
            values[dial.ordinal] = saved.optDouble(dial.ordinal, fallback.toDouble()).toFloat()
                .takeIf { it.isFinite() }?.coerceIn(dial.low, dial.high) ?: fallback
        }
        for (i in 9..12) values[i] = saved.optInt(i, values[i].toInt())
            .coerceIn(0, if (i < 11) 1 else 3).toFloat()
        values[13] = saved.optDouble(13, 0.0).toFloat().takeIf { it.isFinite() }
            ?.coerceIn(-180f, 180f) ?: 0f
        settlePlacement()
        updateLabels()
    }

    private fun degrees(height: Float) =
        Math.toDegrees(asin((height / get(SonKuDial.DISTANCE)).coerceIn(-1f, 1f)).toDouble()).toFloat()

    private fun settlePlacement() {
        values[SonKuDial.DISTANCE.ordinal] = get(SonKuDial.DISTANCE).coerceAtMost(roomDistances[room])
        val elevation = SonKuDial.ELEVATION
        values[elevation.ordinal] = get(elevation).coerceIn(min(elevation), max(elevation))
    }

    private fun updateLabels() {
        for (dial in SonKuDial.entries) {
            val value = get(dial)
            val signed = (dial == SonKuDial.GAIN || dial == SonKuDial.EAR_ALIGN) && value > 0f
            labels[dial.ordinal] = (if (signed) "+" else "") + dial.unit.text(value)
        }
    }

    companion object {
        val roomNames = listOf("OFF", "SQUARE", "CHAMBER", "LARGE")
        val roomDisplays = listOf("ROOM OFF", "7.2 × 7.2 m", "14.4 × 14.4 m", "28.8 × 28.8 m")
        private val roomHeights = floatArrayOf(3.2f, 3.2f, 4.8f, 7.2f)
        private val roomDistances = floatArrayOf(10f, 3.1f, 6.7f, 10f)

        // Upstream factory scenes, with the existing Browser P99 stage as default.
        // The final fields are motion, direction, room, voicing and stage position.
        private fun scene(speed: Float, spread: Float, gain: Float, distance: Float,
            reflections: Float, reverb: Float, orbit: Boolean, voicing: Int) =
            floatArrayOf(speed, spread, 0f, 20f * log10(gain), distance, 0f, 0f, reflections, reverb,
                if (orbit) 1f else 0f, 1f, 3f, voicing.toFloat(), 0f)
        private val presets = listOf(
            "ORBIT STAGE · DEFAULT" to scene(12f, 127f, 1.8f, 2.7f, 1f, .77f, true, 1),
            "MUSIC" to scene(6.5f, 82f, 1.9f, 3.1f, 1f, .62f, true, 1),
            "STUDIO" to scene(12f, 76f, 1.65f, 4.8f, .94f, .72f, false, 2),
            "WIDE" to scene(12f, 98f, 1.7f, 7.5f, 1f, .84f, false, 3),
            "DEEP" to scene(12f, 106f, 1.8f, 10f, 1f, 1f, false, 0),
            "ORBIT" to scene(8.5f, 82f, 1.75f, 6.5f, 1f, .83f, true, 0)
        )
        val presetNames = presets.map { it.first }.toTypedArray()
    }
}
