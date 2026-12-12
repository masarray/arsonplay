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
    @Test fun autoFollowsAndroidMediaSelectionAcrossHotplugAndSameInventorySwitches() {
        val connected = listOf(phone, usb, tws)
        assertEquals(tws, rankedOutputs(connected, "", listOf(tws.id)).first())
        assertEquals(usb, rankedOutputs(connected, "", listOf(usb.id)).first())
        assertEquals(phone, rankedOutputs(listOf(phone), "", listOf(usb.id)).first())
        assertEquals(usb, rankedOutputs(connected, "usb", listOf(tws.id)).first())
    }

    @Test fun autoTriesAndroidMediaRoutingBeforeAlternativePhysicalOutputs() {
        val plans = routeAttempts(AudioRoute(10, tws.id, false), listOf(tws, usb, phone), null,
            preferAndroidFallback = true)
        assertEquals(listOf(tws.id, 0, usb.id, phone.id), plans.map { it.output }.filter { it >= 0 }.distinct())
        assertTrue(plans.filter { it.output == 0 || it.output == phone.id }.none { it.listenMic })
    }

    @Test fun autoMonitorSelectsWiredOrUsbWithoutOverridingExplicitOutput() {
        val normal = rankedOutputs(listOf(phone, tws, wired, usb), "", listOf(tws.id))
        assertEquals(tws, monitoringOutputs(normal, "", false).first())
        assertEquals(usb, monitoringOutputs(normal, "", true).first())
        assertEquals(wired, monitoringOutputs(normal.filter { it != usb }, "usb", true).first())
        val pinned = rankedOutputs(normal, "tws")
        assertEquals(tws, monitoringOutputs(pinned, "tws", true).first())
        assertFalse(tws.kind.monitorSafe)
    }

    @Test fun preserveOutputIfInputFailsAndAvoidSpeakerFeedback() {
        val request = AudioRoute(10, 4, true)
        val plans = routeAttempts(request, listOf(usb, tws, phone), null)
        assertEquals(request, plans[0])
        assertEquals(AudioRoute(-1, 4, false), plans[1])
        assertTrue(plans.filter { it.output == tws.id }.none { it.listenMic })
        assertTrue(plans.filter { it.output == 1 || it.output == 0 }.none { it.listenMic })
        assertTrue(plans.any { it.input == 10 && it.output == -1 })
        assertEquals(plans.distinct(), plans)
    }
    @Test fun failedOutputSwitchPrefersPreviousVerifiedOutputBeforeGenericFallback() {
        val request = AudioRoute(10, usb.id, true)
        val plans = routeAttempts(request, listOf(usb, phone, wired), null,
            preferAndroidFallback = true, previousOutput = wired)
        assertEquals(listOf(usb.id, wired.id, 0, phone.id),
            plans.map { it.output }.filter { it >= 0 }.distinct())
        assertTrue(plans.first { it.output == wired.id }.listenMic)
    }
    @Test fun healthyOutputSurvivesInputChangesAndRetries() {
        assertEquals(8, retainedOutput(8, 4, 4, setOf(4, 8), 1))
        assertEquals(4, retainedOutput(4, 4, 4, setOf(4, 8), 0))
        assertNull(retainedOutput(8, 4, 4, setOf(4), 0))
        assertNull(retainedOutput(8, 4, 4, setOf(4, 8), 2))
        assertNull(retainedOutput(8, 4, 1, setOf(4, 8, 1), 0))
    }
    @Test fun sourceFailureDoesNotReleaseAnExistingConsumer() {
        assertTrue(wantsNativeOutput(false, true))
        assertTrue(wantsNativeOutput(true, false))
        assertFalse(wantsNativeOutput(false, false))
        assertTrue(outputStillUsable(usb.id, usb.id, setOf(usb.id, phone.id), 1))
        assertFalse(outputStillUsable(usb.id, usb.id, setOf(phone.id), 0))
        assertFalse(outputStillUsable(usb.id, usb.id, setOf(usb.id), 2))
    }

    @Test fun stalledRouteOnlyKeepsTheLatestIntentPending() {
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        val entered = java.util.concurrent.CountDownLatch(1)
        val unblock = java.util.concurrent.CountDownLatch(1)
        val done = java.util.concurrent.CountDownLatch(1)
        val applied = mutableListOf<Int>()
        val routes = LatestRouteWork(executor)
        try {
            routes.submit {
                applied.add(0)
                entered.countDown()
                unblock.await(5, java.util.concurrent.TimeUnit.SECONDS)
            }
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            for (i in 1..31) routes.submit { applied.add(i) }
            routes.submit { applied.add(32); done.countDown() }
            unblock.countDown()
            assertTrue(done.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(listOf(0, 32), applied)
        } finally {
            unblock.countDown()
            executor.shutdownNow()
        }
    }

    @Test fun mediaAllocationDoesNotReplaceExistingRouting() {
        val busy = List(12) { "INPUT L/R" } + "LOCAL MEDIA"
        assertEquals(12, mediaSlot(busy, List(13) { true }, 12))
        val free = busy.toMutableList().also { it[2] = "UNASSIGNED" }
        assertEquals(2, mediaSlot(free, List(13) { true }, 12))
        assertEquals(12, mediaSlot(free, List(13) { it != 2 }, 12))
        free[4] = "LOCAL MEDIA"
        assertEquals(4, mediaSlot(free, List(13) { true }, 12))
    }
    @Test fun outputOnlyWorksWithoutMicrophone() {
        val plans = routeAttempts(AudioRoute(-1, 8, false), listOf(tws, phone), null)
        assertEquals(listOf(8, 1, 0), plans.map { it.output })
        assertTrue(plans.all { it.input == -1 && !it.listenMic })
        assertEquals(8000L, recoveryDelay(100))
    }
}
