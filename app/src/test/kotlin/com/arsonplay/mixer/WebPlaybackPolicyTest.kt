package com.arsonplay.mixer

import org.junit.Assert.*
import org.junit.Test

class WebPlaybackPolicyTest {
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
    @Test fun activeReturnSuppressesDryPlaybackAndRecoveryRestoresControls() {
        assertTrue(WebPlaybackPolicy.directAudible(false,false))
        assertFalse(WebPlaybackPolicy.directAudible(false,true))
        assertTrue(WebPlaybackPolicy.directAudible(false,false))
    }
}
