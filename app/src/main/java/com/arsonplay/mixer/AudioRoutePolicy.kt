package com.arsonplay.mixer

// Platform-independent route policy. Android inventory is adapted in MainActivity.
// System default (0) is the last output fallback, never a promise of a specific device.
internal enum class EndpointKind(val priority: Int, val monitorSafe: Boolean) {
    USB(0, true), WIRED(1, true), BLUETOOTH(2, true), SPEAKER(3, false), OTHER(4, false)
}
internal data class Endpoint(val id: Int, val key: String, val kind: EndpointKind)
internal fun rankedOutputs(endpoints: List<Endpoint>, preferred: String): List<Endpoint> =
    endpoints.sortedWith(compareBy<Endpoint> { if (preferred.isNotEmpty() && it.key == preferred) 0 else 1 }
        .thenBy { it.kind.priority }.thenBy { it.id })

internal data class AudioRoute(val input: Int, val output: Int, val listenMic: Boolean, val returnInput: Boolean = false)

// Try to retain the chosen output even if capture fails. Never silently patch
// an armed microphone to a speaker or unidentified default endpoint.
internal fun routeAttempts(requested: AudioRoute, outputs: List<Endpoint>, alternateInput: Int?): List<AudioRoute> {
    val attempts = linkedSetOf(requested)
    if (requested.output >= 0) {
        if (requested.input >= 0) attempts.add(AudioRoute(-1, requested.output, false))
        for (output in outputs + Endpoint(0, "", EndpointKind.OTHER)) {
            if (output.id == requested.output) continue
            attempts.add(requested.copy(output = output.id,
                listenMic = requested.listenMic && output.kind.monitorSafe))
            if (requested.input >= 0) attempts.add(AudioRoute(-1, output.id, false))
        }
    }
    if (requested.input >= 0) attempts.add(requested.copy(output = -1, listenMic = false))
    if (alternateInput != null && alternateInput != requested.input)
        attempts.add(AudioRoute(alternateInput, -1, false))
    return attempts.toList()
}

internal fun recoveryDelay(failures: Int): Long = 500L shl failures.coerceIn(0, 4)
