package com.arsonplay.mixer

import kotlin.math.floor
import kotlin.math.roundToInt

internal fun visibleChannels(consoleWidth: Float, selectorWidth: Float, channelCount: Int): Int {
    val strip = 116f
    val pitch = 114f
    return floor((consoleWidth - selectorWidth - strip) / pitch).toInt().coerceIn(1, channelCount)
}

internal const val MIXER_STRIP_GAP = 3f

internal fun mixerStripWidth(deckWidth: Float, start: Float, inputCount: Int): Float =
    ((deckWidth - start - MIXER_STRIP_GAP * inputCount) / (inputCount + 1)).coerceAtMost(138f)

/** Canonical PLAYER geometry, shared by Canvas and embedded browser bounds. */
internal data class PlayerLayout(val strips: Boolean, val selected: Boolean, val sourceX: Float, val left: Float, val right: Float, val stripWidth: Float = 116f) {
    fun browserBounds(originX: Float, scale: Float, width: Int, height: Int, safe: IntArray): BrowserBounds {
        val browserLeft = if (strips) (originX + left * scale).roundToInt() else safe[0]
        val browserRight = if (strips) (originX + right * scale).roundToInt() else width - safe[2]
        return BrowserBounds(browserLeft, safe[1], browserRight, height - safe[3])
    }

    companion object {
        const val top = 49f
        const val bottom = 388f
        fun resolve(width: Float, wide: Boolean): PlayerLayout {
            if (wide) return PlayerLayout(false, false, 0f, 5f, width - 5f)
            val strip = (width * .19f).coerceAtMost(116f)
            val source = strip + 6f
            return PlayerLayout(true, true, source, source + strip + 8f, width - 5f, strip)
        }

        fun file(width: Float): PlayerLayout {
            val strips = width >= 540f
            val selected = strips && width >= 740f
            val source = if (selected) 122f else 0f
            return PlayerLayout(strips, selected, source, if (strips) source+124f else 5f,
                width-if (strips) 126f else 5f)
        }
    }
}

internal data class BrowserBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)


// Keep the return strip within reach while all four processors remain visible.
internal data class FxPhoneLayout(val returnWidth: Float, val left: Float, val right: Float) {
    val width get() = right - left
    val tabWidth get() = width / 4f
    val bankWidth get() = width.coerceAtMost(530f)
    val bankLeft get() = left + (width - bankWidth) * .5f
    fun parameterX(index: Int, count: Int) = bankLeft + bankWidth * (index + .5f) / count

    companion object {
        fun resolve(width: Float): FxPhoneLayout {
            val strip = (width * .25f).coerceIn(88f, 116f)
            return FxPhoneLayout(strip, strip + 8f, width - 8f)
        }
    }
}
