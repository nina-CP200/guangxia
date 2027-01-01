package com.guangxia.filmtools.ui

import com.guangxia.filmtools.camera.RawCameraReading
import com.guangxia.filmtools.core.ReadingStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainViewModelReadingGateTest {
    @Test
    fun unlockedMeterAcceptsCameraUpdates() {
        assertTrue(shouldAcceptCameraReading(exposureLocked = false, hasReading = true))
    }

    @Test
    fun restoredLockAcceptsTheFirstCameraReading() {
        assertTrue(shouldAcceptCameraReading(exposureLocked = true, hasReading = false))
    }

    @Test
    fun lockFreezesUpdatesAfterAReadingExists() {
        assertFalse(shouldAcceptCameraReading(exposureLocked = true, hasReading = true))
    }

    @Test
    fun compatibilityGateAcceptsThreeStableSamples() {
        assertTrue(compatibilityBatchIsConsistent(List(3) { sample() }))
    }

    @Test
    fun compatibilityGateRejectsAThreeSampleExposureJump() {
        assertFalse(
            compatibilityBatchIsConsistent(
                listOf(sample(), sample(), sample(iso = 1600)),
            ),
        )
    }

    private fun sample(iso: Int = 800) = RawCameraReading(
        aperture = 1.6,
        exposureSeconds = 1.0 / 100.0,
        iso = iso,
        status = ReadingStatus.NORMAL,
        regionLuminance = 100.0,
    )
}
