package com.arsonplay.mixer

import org.junit.Assert.assertEquals
import org.junit.Test

class MixerLayoutTest {
    @Test
    fun ownerReferenceFitsSixMixStripsOrFiveSendStripsAlongsideTheMaster() {
        assertEquals(6, visibleChannels(873f, 0f, 12))
        assertEquals(5, visibleChannels(873f, 145f, 12))
        assertEquals(5, visibleChannels(740f, 0f, 12))
        assertEquals(1, visibleChannels(358f, 91f, 12))
    }
    @Test
    fun wideFiveChannelBankUsesItsPitchForStripWidthInsteadOfExtraGaps() {
        val count = visibleChannels(785f, 0f, 12)
        val width = mixerStripWidth(785f, 5f, count)
        assertEquals(6, count + 1)
        assertEquals(785f, 5f + count * (width + 6f) + width, 0.01f)
    }
}
