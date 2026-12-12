package com.arsonplay.mixer

// Platform-independent route policy. Android inventory is adapted in MainActivity.
// System default (0) is the last output fallback, never a promise of a specific device.
internal enum class EndpointKind(val priority: Int, val monitorSafe: Boolean) {
    USB(0, true), WIRED(1, true), BLUETOOTH(2, false), DIGITAL(3, false), SPEAKER(4, false), OTHER(5, false)
}
internal data class Endpoint(val id: Int, val key: String, val kind: EndpointKind)
internal fun rankedOutputs(endpoints: List<Endpoint>, preferred: String,
    androidMediaRoute: List<Int> = emptyList()): List<Endpoint> {
    val active = androidMediaRoute.withIndex().associate { it.value to it.index }
    return endpoints.sortedWith(compareBy<Endpoint> { if (preferred.isNotEmpty() && it.key == preferred) 0 else 1 }
        .thenBy { active[it.id] ?: Int.MAX_VALUE }.thenBy { it.kind.priority }.thenBy { it.id })
}

// Explicit output selection wins. In AUTO, prioritize a low-latency
// monitoring endpoint only after the user has armed monitoring.
internal fun monitoringOutputs(ranked: List<Endpoint>, preferred: String, armed: Boolean): List<Endpoint> {
    if (!armed || preferred.isNotEmpty() && ranked.any { it.key == preferred }) return ranked
    return ranked.sortedBy { !it.kind.monitorSafe }
}

internal data class AudioRoute(val input: Int, val output: Int, val listenMic: Boolean, val returnInput: Boolean = false, val splitOutput: Boolean = false)

// Try to retain the chosen output even if capture fails. Never silently patch
// an armed microphone to a speaker or unidentified default endpoint.
internal fun routeAttempts(requested: AudioRoute, outputs: List<Endpoint>, alternateInput: Int?,
    preferAndroidFallback: Boolean = false, previousOutput: Endpoint? = null): List<AudioRoute> {
    val attempts = linkedSetOf(requested)
    if (requested.output >= 0) {
        if (requested.input >= 0) attempts.add(AudioRoute(-1, requested.output, false, splitOutput = requested.splitOutput))
        val androidDefault = Endpoint(0, "", EndpointKind.OTHER)
        val fallback = if (preferAndroidFallback) listOf(androidDefault) + outputs else outputs + androidDefault
        val available = listOfNotNull(previousOutput) + fallback
        for (output in available) {
            if (output.id == requested.output) continue
            attempts.add(requested.copy(output = output.id,
                listenMic = requested.listenMic && output.kind.monitorSafe))
            if (requested.input >= 0) attempts.add(AudioRoute(-1, output.id, false, splitOutput = requested.splitOutput))
        }
    }
    if (requested.input >= 0) attempts.add(requested.copy(output = -1, listenMic = false))
    if (alternateInput != null && alternateInput != requested.input)
        attempts.add(AudioRoute(alternateInput, -1, false))
    return attempts.toList()
}

internal fun recoveryDelay(failures: Int): Long = 500L shl failures.coerceIn(0, 4)

/** Preserve first sound and keep the native consumer available during source gaps.
 * A removed or faulted endpoint still needs recovery, including during a gap. */
internal fun wantsNativeOutput(sourceDemand: Boolean, hadOutput: Boolean): Boolean =
    sourceDemand || hadOutput

internal fun outputStillUsable(actual: Int, request: Int?, available: Set<Int>, faults: Int): Boolean =
    actual >= 0 && faults and 2 == 0 && (actual in available || request == 0 && actual == 0)

/** Keep a verified fallback on unrelated input changes. Explicit output
 * changes, removed devices and output faults require a fresh route. */
internal fun retainedOutput(previous: Int?, previousDesired: Int?, desired: Int,
    available: Set<Int>, faultMask: Int): Int? =
    previous?.takeIf { it >= 0 && faultMask and 2 == 0 &&
        (it == desired || (previousDesired == desired && (it == 0 || it in available))) }

/** Reserve index is always valid. Never replace a configured source.
 * Only auto-assign free channels already able to pass audible signal. */
internal fun mediaSlot(sources: List<String>, usable: List<Boolean>, reserve: Int): Int =
    (0 until reserve).firstOrNull { sources[it] == "LOCAL MEDIA" }
        ?: (0 until reserve).firstOrNull { sources[it] == "UNASSIGNED" && usable[it] }
        ?: reserve
