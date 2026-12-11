package com.arsonplay.mixer

/** Main-thread intent adapter. Native accepted controls are authoritative for
 * the renderer; the cache records only successful native publications.
 * No per-drag allocations, worker queues or JNI full snapshot for scalar edits.
 * Structural intent uses stable IDs; native session prepares the render graph. */
internal class MixerControlDispatch(size: Int) {
    companion object {
        const val STRIDE = 29
        const val MAIN = 13 * STRIDE
        const val SIZE = MAIN + 25
    }
    private val last = FloatArray(size)
    private val delta = FloatArray(size * 2)
    private var initialized = false
    fun publish(next: FloatArray): Boolean {
        require(next.size == last.size)
        var count = 0
        if (initialized) {
            for (i in next.indices) if (next[i] != last[i]) {
                delta[count*2] = i.toFloat()
                delta[count*2+1] = next[i]
                count++
            }
            if (count == 0) return true
        }
        val accepted = if (!initialized || count * 2 >= next.size)
            NativeAudio.submitSession(next) else NativeAudio.submitSessionChanges(delta, count)
        if (accepted) {
            next.copyInto(last)
            initialized = true
        } else {
            NativeAudio.readSession(last)
            initialized = true
        }
        return accepted
    }
}
