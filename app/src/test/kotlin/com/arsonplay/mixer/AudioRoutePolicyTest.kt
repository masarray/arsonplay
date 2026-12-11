package com.arsonplay.mixer

import org.junit.Assert.*
import org.junit.Test

class AudioRoutePolicyTest {
    private val usb = Endpoint(4, "usb", EndpointKind.USB)
    private val tws = Endpoint(8, "tws", EndpointKind.BLUETOOTH)
    private val phone = Endpoint(1, "phone", EndpointKind.SPEAKER)
    private val wired = Endpoint(5, "wired", EndpointKind.WIRED)
    @Test fun automaticPriorityAndMissingManualFallback() {
        val all = listOf(phone, tws, wired, usb)
        assertEquals(listOf(usb, wired, tws, phone), rankedOutputs(all, ""))
        assertEquals(tws, rankedOutputs(all, "tws").first())
        assertEquals(tws, rankedOutputs(listOf(phone, tws), "usb").first())
        assertEquals(phone, rankedOutputs(listOf(phone), "").first())
    }
    @Test fun preserveOutputIfInputFailsAndAvoidSpeakerFeedback() {
        val request = AudioRoute(10, 4, true)
        val plans = routeAttempts(request, listOf(usb, tws, phone), null)
        assertEquals(request, plans[0])
        assertEquals(AudioRoute(-1, 4, false), plans[1])
        assertTrue(plans.any { it.output == 8 && it.listenMic })
        assertTrue(plans.filter { it.output == 1 || it.output == 0 }.none { it.listenMic })
        assertTrue(plans.any { it.input == 10 && it.output == -1 })
        assertEquals(plans.distinct(), plans)
    }
    @Test fun outputOnlyWorksWithoutMicrophone() {
        val plans = routeAttempts(AudioRoute(-1, 8, false), listOf(tws, phone), null)
        assertEquals(listOf(8, 1, 0), plans.map { it.output })
        assertTrue(plans.all { it.input == -1 && !it.listenMic })
        assertEquals(8000L, recoveryDelay(100))
    }
}
