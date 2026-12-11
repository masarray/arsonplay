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

    @Test fun directPlaybackFaderCanRecoverFromZero() {
        val muted = DeviceVolume(0, 0, 15, false)
        assertEquals(true, muted.adjustable)
        assertEquals(1f, muted.faderPosition, 0f)
        assertEquals(8, muted.at(1f - .5f))
        assertEquals(15, muted.at(1f - 0f))
        assertEquals(false, DeviceVolume(3, 0, 15, true).adjustable)
        assertEquals(false, DeviceVolume(3, 3, 3, false).adjustable)
    }

    @Test fun fixedZeroRangeIsSafe() {
        val volume = DeviceVolume(3, 3, 3, true)
        assertEquals(0f, volume.fraction, 0f)
        assertEquals(3, volume.at(0.5f))
    }
}
