package com.arsonplay.mixer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DelayTempoTest {
    @Test fun averagesThreeBeatsAndIgnoresDoubleTap() {
        val tempo = DelayTempo()
        assertNull(tempo.tap(1000))
        assertNull(tempo.tap(1080))
        assertEquals(500f, tempo.tap(1500)!!, 0f)
        assertEquals(510f, tempo.tap(2020)!!, 0f)
        assertEquals(500f, tempo.tap(2500)!!, 0f)
        assertEquals(520f, tempo.tap(3060)!!, 0f)
        assertNull(tempo.tap(5000))
        assertEquals(1000f, tempo.tap(6000)!!, 0f)
    }

    @Test fun divisionsFollowBeatAndRecoverTempoFromSavedTime() {
        assertEquals(500f, DelayDivision.QUARTER.delayMs(500f), 0f)
        assertEquals(375f, DelayDivision.DOTTED_EIGHTH.delayMs(500f), 0f)
        assertEquals(250f, DelayDivision.EIGHTH.delayMs(500f), 0f)
        assertEquals(166.67f, DelayDivision.TRIPLET_EIGHTH.delayMs(500f), .01f)
        assertEquals(125f, DelayDivision.SIXTEENTH.delayMs(500f), 0f)
        assertEquals(500f, DelayDivision.EIGHTH.beatMs(250f), 0f)
        assertEquals(1500f, DelayDivision.QUARTER.delayMs(1500f), 0f)
    }
}
