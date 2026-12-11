package com.arsonplay.mixer

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerRouteTest {
    @Test fun activeReturnOwnsThePhysicalStereoPair() {
        for (input in 1..3) assertEquals(0, playerRoute(input, true, false))
        assertEquals(5, playerRoute(5, true, true))
        assertEquals(0, playerRoute(5, true, false))
        assertEquals(4, playerRoute(4, true, false))
    }

    @Test fun ordinaryRoutesResumeWithoutReturnAndInvalidSourcesStaySilent() {
        for (input in 1..4) assertEquals(input, playerRoute(input, false, false))
        assertEquals(0, playerRoute(5, false, false))
        assertEquals(0, playerRoute(-1, false, false))
    }
}
