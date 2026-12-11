package com.arsonplay.mixer

/** Main-thread intent adapter. Native accepted controls are authoritative for
 * the renderer; the cache records only successful native publications.
 * No per-drag allocations, worker queues or JNI full snapshot for scalar edits.
 * Structural/full session projection still uses the legacy fixed-slot ABI. */
internal class MixerControlDispatch(size: Int) {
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
            NativeAudio.apply(next) else NativeAudio.applyChanges(delta, count)
        if (accepted) {
            next.copyInto(last)
            initialized = true
        } else {
            NativeAudio.readAcceptedControls(last)
            initialized = true
        }
        return accepted
    }
}
