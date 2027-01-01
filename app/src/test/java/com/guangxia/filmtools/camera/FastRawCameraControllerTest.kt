package com.guangxia.filmtools.camera

import android.hardware.camera2.CameraMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FastRawCameraControllerTest {
    @Test fun `TimestampFrameMatcher skips settle frame and pairs out-of-order callbacks`() {
        val matcher = TimestampFrameMatcher<String, Int>(settleCount = 1, requiredPairs = 1)

        // Frame 1 (settle frame) arrives and must be ignored.
        matcher.onImageData(100L, 1)
        matcher.onMatchingResult(100L, "settle")

        // Frame 2: image arrives BEFORE TotalCaptureResult (common in Camera2).
        matcher.onImageData(200L, 42)
        matcher.onMatchingResult(200L, "applied-2")

        val matched = matcher.await(100L)
        assertNotNull(matched)
        assertEquals(1, matched!!.size)
        assertEquals(200L, matched[0].timestampNanos)
        assertEquals("applied-2", matched[0].result)
        assertEquals(42, matched[0].data)
    }

    @Test fun `TimestampFrameMatcher collects two consecutive matched frames for PTC`() {
        val matcher = TimestampFrameMatcher<String, Int>(settleCount = 1, requiredPairs = 2)

        matcher.onMatchingResult(10L, "settle")
        matcher.onImageData(10L, 0)

        matcher.onMatchingResult(20L, "ptc-a")
        matcher.onImageData(20L, 100)

        matcher.onImageData(30L, 200)
        matcher.onMatchingResult(30L, "ptc-b")

        val matched = matcher.await(100L)
        assertNotNull(matched)
        assertEquals(2, matched!!.size)
        assertEquals(20L to 100, matched[0].timestampNanos to matched[0].data)
        assertEquals(30L to 200, matched[1].timestampNanos to matched[1].data)
    }

    @Test fun `manualSettingsMatch rejects AE_MODE_ON and tolerates small HAL rounding`() {
        assertFalse(
            manualSettingsMatch(
                appliedAeMode = CameraMetadata.CONTROL_AE_MODE_ON,
                appliedIso = 800,
                appliedExpNanos = 10_000_000L,
                targetIso = 800,
                targetExpNanos = 10_000_000L,
            ),
        )
        assertTrue(
            manualSettingsMatch(
                appliedAeMode = CameraMetadata.CONTROL_AE_MODE_OFF,
                appliedIso = 800,
                appliedExpNanos = 10_200_000L,
                targetIso = 800,
                targetExpNanos = 10_000_000L,
            ),
        )
        assertFalse(
            manualSettingsMatch(
                appliedAeMode = CameraMetadata.CONTROL_AE_MODE_OFF,
                appliedIso = 400,
                appliedExpNanos = 10_000_000L,
                targetIso = 800,
                targetExpNanos = 10_000_000L,
            ),
        )
    }

    @Test fun `computePreviewFillCenterTransform matches 16x10 portrait box on 4x3 sensor`() {
        // 1440x1080 sensor rotated 90 deg -> upright 1080x1440 (aspect 0.75)
        // Inside 1000x625 (16:10, aspect 1.6) portrait TextureView: scaleX = 1, scaleY = 1.6 / 0.75 = 2.1333
        val spec = computePreviewFillCenterTransform(
            viewWidth = 1000,
            viewHeight = 625,
            bufferWidth = 1440,
            bufferHeight = 1080,
            sensorOrientation = 90,
            displayRotationDegrees = 0,
        )
        assertEquals(0f, spec.rotationDegrees, 1e-4f)
        assertEquals(1f, spec.scaleX, 1e-4f)
        assertEquals(1.6f / 0.75f, spec.scaleY, 1e-3f)
    }

    @Test fun `selectMatchingPreviewSize prefers 4x3 preview matching RAW sensor aspect`() {
        val candidates = listOf(
            3840 to 2160,
            1920 to 1080,
            1440 to 1080,
            1280 to 960,
            640 to 480,
        )
        val picked = ShotNoiseRawMeter.selectMatchingPreviewSize(candidates, rawWidth = 4080, rawHeight = 3072)
        // 1280x960 and 1440x1080 are both 4:3; 1280x960 is closest to preferred 1280 long edge.
        assertEquals(1280 to 960, picked)
    }
}
