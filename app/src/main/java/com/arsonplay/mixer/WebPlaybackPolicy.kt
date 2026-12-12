package com.arsonplay.mixer

internal enum class WebAudio(val label: String) {
    Mixer("Mixer · route browser PCM"),
    Direct("Direct · Android output"),
    Silent("Silent web"),
    UsbReturn("USB return · stereo from another player")
}

/** Requested USB return is not an active output. Preserve direct listening
 * until a real return input AND output have been admitted. Explicit silence
 * remains authoritative, even when the requested return is unavailable. */
internal object WebPlaybackPolicy {
    fun availableSources(mixerSupported: Boolean): List<WebAudio> =
        WebAudio.entries.filter { mixerSupported || it != WebAudio.Mixer }

    fun effectiveSource(requested: WebAudio, mixerSupported: Boolean): WebAudio =
        if (requested == WebAudio.Mixer && !mixerSupported) WebAudio.Direct else requested

    fun returnReady(returnInput: Boolean, capturing: Boolean, outputId: Int): Boolean =
        returnInput && capturing && outputId >= 0

    fun nativeBrowserActive(pcmAdmitted: Boolean, outputReady: Boolean): Boolean =
        pcmAdmitted && outputReady

    fun directAudible(silent: Boolean, activeReturn: Boolean): Boolean =
        !silent && !activeReturn

    fun directControls(ownedMedia: Boolean, activeReturn: Boolean): Boolean =
        !ownedMedia && !activeReturn
}
