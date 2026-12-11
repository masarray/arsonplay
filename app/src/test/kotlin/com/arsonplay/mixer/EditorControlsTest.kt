package com.arsonplay.mixer

import org.junit.Assert.assertEquals
import org.junit.Test

class EditorControlsTest {
    @Test
    fun referenceThumbPositionsAndDragValuesStayInSync() {
        val controls = compressorControls + gateControls
        val centers = listOf(255f, 191f, 209f, 241f, 177f, 239f, 192f, 209f, 250f, 177f)
        for ((control, center) in controls.zip(centers)) {
            assertEquals(center, 108f + 245f * control.position(control.initial), .001f)
            assertEquals(control.max, control.valueAt(0f), .001f)
            assertEquals(control.min, control.valueAt(1f), .001f)
            for (i in 0..20) {
                val p = i / 20f
                assertEquals(p, control.position(control.valueAt(p)), .001f)
            }
        }
    }
}
