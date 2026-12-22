package com.arsonplay.mixer

import org.junit.Assert.assertEquals
import org.junit.Test

class MixerLayoutTest {
    @Test fun playerUsesApprovedGeometryAndNeverOverlapsBrowser() {
        val reference = PlayerLayout.resolve(873f, false)
        assertEquals(true, reference.selected)
        assertEquals(122f, reference.sourceX, .001f)
        assertEquals(246f, reference.left, .001f)
        assertEquals(868f, reference.right, .001f)
        assertEquals(388f, PlayerLayout.bottom, .001f)
        assertEquals(339f, PlayerLayout.bottom - PlayerLayout.top, .001f)
        for (width in listOf(358f, 539f, 540f, 739f, 740f, 873f, 1600f)) {
            val normal = PlayerLayout.resolve(width, false)
            val wide = PlayerLayout.resolve(width, true)
            assertEquals(true, normal.strips)
            assertEquals(true, normal.selected)
            org.junit.Assert.assertTrue(normal.right - normal.left >= 200f)
            if (normal.strips) {
                org.junit.Assert.assertTrue(normal.left >= normal.sourceX + normal.stripWidth)
                org.junit.Assert.assertEquals(width - 5f, normal.right, .001f)
            }
            assertEquals(false, wide.strips)
            assertEquals(5f, wide.left, .001f)
            assertEquals(width-5f, wide.right, .001f)
        }
    }
    @Test fun localFilePlayerRetainsItsMainStripSpace() {
        val layout = PlayerLayout.file(873f)
        assertEquals(747f, layout.right, .001f)
        assertEquals(false, PlayerLayout.file(500f).strips)
    }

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
        assertEquals(785f, 5f + count * (width + MIXER_STRIP_GAP) + width, 0.01f)
    }

    @Test fun browserUsesFullSafeHeightBetweenMixerStrips() {
        val layout = PlayerLayout.resolve(873f, false)
        assertEquals(BrowserBounds(268, 16, 890, 400),
            layout.browserBounds(22f, 1f, 920, 412, intArrayOf(18, 16, 12, 12)))
    }

    @Test fun expandedBrowsersUseEntireSafeArea() {
        val insets = intArrayOf(21, 9, 14, 4)
        for (layout in listOf(PlayerLayout.resolve(873f, true), PlayerLayout.resolve(500f, true))) {
            assertEquals(BrowserBounds(21, 9, 1006, 504),
                layout.browserBounds(21f, 1f, 1020, 508, insets))
        }
    }
}
