package com.arsonplay.mixer

/** Requested USB return is not an active output. Preserve direct listening
 * until a real return input AND output have been admitted. Explicit silence
 * remains authoritative, even when the requested return is unavailable. */
internal object WebPlaybackPolicy {
    fun returnReady(returnInput: Boolean, capturing: Boolean, outputId: Int): Boolean =
        returnInput && capturing && outputId >= 0

    fun directAudible(silent: Boolean, activeReturn: Boolean): Boolean =
        !silent && !activeReturn

    fun directControls(ownedMedia: Boolean, activeReturn: Boolean): Boolean =
        !ownedMedia && !activeReturn
}
