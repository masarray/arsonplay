package com.arsonplay.mixer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FaderLawTest {
    @Test
    fun mixerKnotsMatchApprovedTravel() {
        val stops = listOf(10f to 0f, 0f to .23f, -12f to .46f, -24f to .61f,
            -36f to .73f, -48f to .86f, -60f to 1f)
        for ((db, position) in stops) {
            assertEquals(position, FaderLaw.position(db, false), .0001f)
            assertEquals(db, FaderLaw.value(position, false), .05f)
        }
    }

    @Test
    fun dragMappingIsMonotonicAndBounded() {
        val values = (0..100).map { FaderLaw.value(it / 100f, false) }
        assertTrue(values.zipWithNext().all { (a, b) -> a >= b })
        assertEquals(10f, FaderLaw.value(-1f, false), 0f)
        assertEquals(-60f, FaderLaw.value(2f, false), 0f)
        assertEquals(0f, FaderLaw.value(.5f, true), 0f)
    }
}
