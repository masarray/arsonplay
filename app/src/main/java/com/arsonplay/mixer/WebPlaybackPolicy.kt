package com.arsonplay.mixer

internal enum class WebAudio(val label: String) {
    Mixer("Browser PCM → mixer"),
    Silent("Mute web audio"),
    UsbReturn("External USB return → mixer")
}

internal object WebPlaybackPolicy {
    fun canCapture(source: WebAudio, mixerSupported: Boolean): Boolean =
        source == WebAudio.Mixer && mixerSupported

    fun returnReady(returnInput: Boolean, capturing: Boolean, outputId: Int): Boolean =
        returnInput && capturing && outputId >= 0

    fun nativeBrowserActive(pcmAdmitted: Boolean, outputReady: Boolean): Boolean =
        pcmAdmitted && outputReady
}
