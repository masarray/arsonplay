package com.arsonplay.mixer

internal const val PONG_BUS = 1
internal const val PONG_MAX_MS = 1500f

internal enum class DelayDivision(val label: String, private val beats: Float) {
    QUARTER("1/4", 1f),
    DOTTED_EIGHTH("1/8 D", .75f),
    EIGHTH("1/8", .5f),
    TRIPLET_EIGHTH("1/8 T", 1f / 3f),
    SIXTEENTH("1/16", .25f);

    fun delayMs(beatMs: Float): Float = (beatMs * beats).coerceIn(40f, PONG_MAX_MS)
    fun beatMs(delayMs: Float): Float = delayMs / beats
}

// UI thread only. Ignore double taps and average the last three valid beats.
internal class DelayTempo {
    private val intervals = LongArray(3)
    private var previous: Long? = null
    private var count = 0
    private var next = 0

    fun reset() {
        previous = null
        intervals.fill(0L)
        count = 0
        next = 0
    }

    fun tap(now: Long): Float? {
        val last = previous
        val delta = last?.let { now - it }
        if (delta != null && delta in 0L until 250L) return null
        if (delta == null || delta !in 250L..1500L) {
            reset()
            previous = now
            return null
        }
        previous = now
        intervals[next] = delta
        next = (next + 1) % intervals.size
        count = (count + 1).coerceAtMost(intervals.size)
        return intervals.sum().toFloat() / count
    }
}
