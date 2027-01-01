package com.guangxia.filmtools.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraMeterControllerTest {
    @Test
    fun smoothRangePrefersFixedThirtyForCrossDeviceStability() {
        val selected = selectSmoothPreviewFpsRange(
            listOf(5..60, 15..60, 30..30, 30..60, 60..60),
        )

        assertEquals(30..30, selected)
    }

    @Test
    fun smoothRangeUsesThirtyToSixtyWhenFixedThirtyIsUnavailable() {
        val selected = selectSmoothPreviewFpsRange(listOf(5..60, 30..60, 60..60))

        assertEquals(30..60, selected)
    }

    @Test
    fun smoothRangeRejectsRangesThatCanDropBelowThirty() {
        val selected = selectSmoothPreviewFpsRange(listOf(5..60, 15..30, 24..60))

        assertNull(selected)
    }

    @Test
    fun exposureTimestampAcceptsAdjacentCameraFrames() {
        assertEquals(true, isExposureTimestampMatch(1_000_000_000L, 1_033_000_000L))
    }

    @Test
    fun exposureTimestampRejectsStaleCameraMetadata() {
        assertEquals(false, isExposureTimestampMatch(1_000_000_000L, 32_000_000_000L))
    }

    @Test
    fun postRawBoostContributesToEffectiveSensitivity() {
        assertEquals(200, effectiveSensitivity(100, 200))
        assertEquals(100, effectiveSensitivity(100, null))
    }

    @Test
    fun displayPointMapsInsideCameraCropAfterRotation() {
        val center = displayPointInCrop(0.5f, 0.5f, 100, 200, 500, 1000, 90)
        assertEquals(300f, center.x, 0.001f)
        assertEquals(600f, center.y, 0.001f)

        val topLeft = displayPointInCrop(0f, 0f, 100, 200, 500, 1000, 90)
        assertEquals(100f, topLeft.x, 0.001f)
        assertEquals(1000f, topLeft.y, 0.001f)
    }
}
