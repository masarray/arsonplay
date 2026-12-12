package com.arsonplay.mixer

import org.junit.Assert.*
import org.junit.Test

class WebPlaybackPolicyTest {
    @Test fun startupMixerFallsBackToDirectWhenTheWebViewCannotSupplyExclusivePcm() {
        val fallback = WebPlaybackPolicy.effectiveSource(WebAudio.Mixer, mixerSupported = false)
        assertEquals(WebAudio.Direct, fallback)
        assertTrue(WebPlaybackPolicy.directAudible(fallback == WebAudio.Silent, false))
        assertTrue(WebPlaybackPolicy.directControls(ownedMedia = false, activeReturn = false))
        assertEquals(listOf(WebAudio.Direct, WebAudio.Silent, WebAudio.UsbReturn),
            WebPlaybackPolicy.availableSources(mixerSupported = false))
    }

    @Test fun compatibleMixerAndExplicitAudioChoicesArePreserved() {
        assertEquals(WebAudio.entries, WebPlaybackPolicy.availableSources(mixerSupported = true))
        WebAudio.entries.forEach { source ->
            assertEquals(source, WebPlaybackPolicy.effectiveSource(source, mixerSupported = true))
        }
        listOf(WebAudio.Silent, WebAudio.Direct, WebAudio.UsbReturn).forEach { source ->
            assertEquals(source, WebPlaybackPolicy.effectiveSource(source, mixerSupported = false))
        }
    }

    @Test fun missingPermissionOrUsbOrOutputDoesNotLockBrowser() {
        for (input in listOf(false,true)) for (capture in listOf(false,true)) for (output in listOf(-1,7)) {
            val active = WebPlaybackPolicy.returnReady(input,capture,output)
            assertEquals(input && capture && output >= 0,active)
            assertEquals(!active, WebPlaybackPolicy.directAudible(false,active))
            assertEquals(!active, WebPlaybackPolicy.directControls(false,active))
            assertFalse(WebPlaybackPolicy.directAudible(true,active))
            assertFalse(WebPlaybackPolicy.directControls(true,active))
        }
    }
    @Test fun directRemainsUsableThroughPcmProbeAndOutputLoss() {
        val probing = WebPlaybackPolicy.nativeBrowserActive(pcmAdmitted = false, outputReady = true)
        assertTrue(WebPlaybackPolicy.directAudible(false, probing))
        assertTrue(WebPlaybackPolicy.directControls(probing, false))
        val admitted = WebPlaybackPolicy.nativeBrowserActive(pcmAdmitted = true, outputReady = true)
        assertFalse(WebPlaybackPolicy.directAudible(false, admitted))
        assertFalse(WebPlaybackPolicy.directControls(admitted, false))
        val fault = WebPlaybackPolicy.nativeBrowserActive(pcmAdmitted = true, outputReady = false)
        assertTrue(WebPlaybackPolicy.directAudible(false, fault))
        assertFalse(WebPlaybackPolicy.directAudible(true, fault))
    }

    @Test fun activeReturnSuppressesDryPlaybackAndRecoveryRestoresControls() {
        assertTrue(WebPlaybackPolicy.directAudible(false,false))
        assertFalse(WebPlaybackPolicy.directAudible(false,true))
        assertTrue(WebPlaybackPolicy.directAudible(false,false))
    }
}
