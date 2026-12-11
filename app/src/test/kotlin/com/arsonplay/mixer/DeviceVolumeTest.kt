package com.arsonplay.mixer

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceVolumeTest {
    @Test fun dragUsesOnlyAvailableAndroidVolumeSteps() {
        val volume = DeviceVolume(6, 2, 10, false)
        assertEquals(50, volume.percent)
        assertEquals(2, volume.at(-0.1f))
        assertEquals(6, volume.at(0.5f))
        assertEquals(10, volume.at(1.3f))
    }

    @Test fun fixedZeroRangeIsSafe() {
        val volume = DeviceVolume(3, 3, 3, true)
        assertEquals(0f, volume.fraction, 0f)
        assertEquals(3, volume.at(0.5f))
    }
}
