package com.arsonplay.mixer

import org.junit.Assert.*
import org.junit.Test

class WebPlaybackPolicyTest {
    @Test fun onlySupportedMixerPagesCanFeedWebPcm() {
        assertTrue(WebPlaybackPolicy.canCapture(WebAudio.Mixer, mixerSupported = true))
        assertFalse(WebPlaybackPolicy.canCapture(WebAudio.Mixer, mixerSupported = false))
        for (source in listOf(WebAudio.Silent, WebAudio.UsbReturn)) {
            assertFalse(WebPlaybackPolicy.canCapture(source, mixerSupported = true))
            assertFalse(WebPlaybackPolicy.canCapture(source, mixerSupported = false))
        }
    }

    @Test fun pcmPlaybackRequiresAdmissionAndVerifiedOutput() {
        for (admitted in listOf(false, true)) for (output in listOf(false, true)) {
            assertEquals(admitted && output, WebPlaybackPolicy.nativeBrowserActive(admitted, output))
        }
    }

    @Test fun usbReturnRequiresAcceptedCaptureAndMixerOutput() {
        for (input in listOf(false, true)) for (capture in listOf(false, true)) for (output in listOf(-1, 7)) {
            assertEquals(input && capture && output >= 0, WebPlaybackPolicy.returnReady(input, capture, output))
        }
    }
}
