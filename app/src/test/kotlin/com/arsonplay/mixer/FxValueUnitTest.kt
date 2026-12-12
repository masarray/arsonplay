package com.arsonplay.mixer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FxValueUnitTest {
    @Test fun translatesDisplayedDecayAndFeedbackToNativeValues() {
        assertEquals(.35f, requireNotNull(FxValueUnit.DECAY.parse("2,00", 0f, .72f)), .0001f)
        assertEquals(.72f, requireNotNull(FxValueUnit.DECAY.parse("3.85", 0f, .72f)), .0001f)
        assertEquals(.38f, requireNotNull(FxValueUnit.PERCENT.parse("38", 0f, .72f)), .0001f)
        assertEquals("38%", FxValueUnit.PERCENT.text(.38f))
        assertEquals("2.00 s", FxValueUnit.DECAY.text(.35f))
    }

    @Test fun invalidTextAndOutOfRangeValuesDoNotApply() {
        for (bad in listOf("", "NaN", "Infinity", "1e2", "-1", "0.249", "3.86", "2,0.0")) {
            assertNull(FxValueUnit.DECAY.parse(bad, 0f, .72f))
        }
        assertNull(FxValueUnit.PERCENT.parse("72.1", 0f, .72f))
        assertNull(FxValueUnit.TIME.parse("1501", 40f, 1500f))
        assertNull(FxValueUnit.BPM.parse("39", 40f, 240f))
    }
}
