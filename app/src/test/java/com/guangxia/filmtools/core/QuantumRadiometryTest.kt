package com.guangxia.filmtools.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class QuantumRadiometryTest {
    @Test fun `two-point PTC agrees across 8x ISO on real OPPO PME110 probe measurements`() {
        // Real hardware measurements from OPPO PME110 (Find X9s Pro, 200MP HP9, f/1.6, 4.634 um^2)
        // on an indoor wall where Lightme on iPhone read ISO 400, f/4, 1/8s (EV100 = 5.00).
        val pixelAreaUm2 = 4.634
        val aperture = 1.6

        val iso100Pt1 = QuantumRadiometry.PtcPoint(
            exposureNanos = 360_000_000L,
            meanSignalDn = 79.11,
            normalizedSignal = 79.11 / 959.0,
            fullRangeDn = 959.0,
            varianceDn2 = 1.321,
            lag1Corr = 0.000,
            saturatedFraction = 0.0,
        )
        val iso100Pt2 = QuantumRadiometry.PtcPoint(
            exposureNanos = 720_000_000L,
            meanSignalDn = 158.20,
            normalizedSignal = 158.20 / 959.0,
            fullRangeDn = 959.0,
            varianceDn2 = 2.340,
            lag1Corr = -0.002,
            saturatedFraction = 0.0,
        )

        val iso800Pt1 = QuantumRadiometry.PtcPoint(
            exposureNanos = 45_000_000L,
            meanSignalDn = 78.60,
            normalizedSignal = 78.60 / 959.0,
            fullRangeDn = 959.0,
            varianceDn2 = 8.15,
            lag1Corr = -0.007,
            saturatedFraction = 0.0,
        )
        val iso800Pt2 = QuantumRadiometry.PtcPoint(
            exposureNanos = 90_000_000L,
            meanSignalDn = 157.40,
            normalizedSignal = 157.40 / 959.0,
            fullRangeDn = 959.0,
            varianceDn2 = 16.12,
            lag1Corr = 0.000,
            saturatedFraction = 0.0,
        )

        val res100 = QuantumRadiometry.characterizeFromTwoPoints(
            pt1 = iso100Pt1,
            pt2 = iso100Pt2,
            calIso = 100,
            minIso = 100,
            pixelAreaUm2 = pixelAreaUm2,
            darkVarianceDn2 = 0.28,
        ) as QuantumRadiometry.PtcCharacterizationResult.Success

        val res800 = QuantumRadiometry.characterizeFromTwoPoints(
            pt1 = iso800Pt1,
            pt2 = iso800Pt2,
            calIso = 800,
            minIso = 100,
            pixelAreaUm2 = pixelAreaUm2,
            darkVarianceDn2 = 0.55,
        ) as QuantumRadiometry.PtcCharacterizationResult.Success

        // Gain per nominal ISO should match closely across 8x analog ISO change.
        assertEquals(res100.gainPerIso, res800.gainPerIso, res100.gainPerIso * 0.06)

        // Implied physical base ISO should expose the ~8x inflation (true ISO_sat ~ 12).
        assertTrue("Expected trueBaseIsoSat ~ 12, got ${res800.trueBaseIsoSat}", res800.trueBaseIsoSat in 10.0..18.0)

        // Converting either frame to EV100 must agree within < 0.1 EV and land near Lightme's 5.00 EV.
        val evFrom100 = QuantumRadiometry.ev100FromRawSignal(
            meanGreenSignal = iso100Pt2.meanSignalDn,
            gainPerIso = res100.gainPerIso,
            appliedIso = 100,
            aperture = aperture,
            exposureSeconds = 0.720,
            pixelAreaUm2 = pixelAreaUm2,
        )
        val evFrom800 = QuantumRadiometry.ev100FromRawSignal(
            meanGreenSignal = iso800Pt2.meanSignalDn,
            gainPerIso = res800.gainPerIso,
            appliedIso = 800,
            aperture = aperture,
            exposureSeconds = 0.090,
            pixelAreaUm2 = pixelAreaUm2,
        )
        assertTrue("ISO 100 ($evFrom100) and ISO 800 ($evFrom800) must agree", abs(evFrom100 - evFrom800) < 0.10)
        assertEquals(5.12, evFrom800, 0.25)
    }

    @Test fun `characterizeFromTwoPoints rejects spatially denoised cooked RAW`() {
        val pt1 = QuantumRadiometry.PtcPoint(50_000_000L, 80.0, 0.08, 959.0, 4.0, lag1Corr = 0.25, 0.0)
        val pt2 = QuantumRadiometry.PtcPoint(100_000_000L, 160.0, 0.16, 959.0, 8.0, lag1Corr = 0.22, 0.0)

        val result = QuantumRadiometry.characterizeFromTwoPoints(pt1, pt2, 800, 100, 4.0)
        assertTrue(result is QuantumRadiometry.PtcCharacterizationResult.Rejected)
        val rejected = result as QuantumRadiometry.PtcCharacterizationResult.Rejected
        assertTrue(rejected.reason.contains("denoised"))
        assertEquals(0.25, rejected.rho1 ?: 0.0, 1e-6)
    }

    @Test fun `characterizeFromTwoPoints rejects saturated and non-linear RAW`() {
        val sat1 = QuantumRadiometry.PtcPoint(50_000_000L, 80.0, 0.08, 959.0, 8.0, 0.01, 0.0)
        val sat2 = QuantumRadiometry.PtcPoint(100_000_000L, 160.0, 0.16, 959.0, 16.0, 0.01, 0.05)
        assertTrue(
            QuantumRadiometry.characterizeFromTwoPoints(sat1, sat2, 800, 100, 4.0)
                is QuantumRadiometry.PtcCharacterizationResult.Rejected,
        )

        val nonLin1 = QuantumRadiometry.PtcPoint(50_000_000L, 80.0, 0.08, 959.0, 8.0, 0.01, 0.0)
        val nonLin2 = QuantumRadiometry.PtcPoint(100_000_000L, 110.0, 0.11, 959.0, 11.0, 0.01, 0.0)
        val nonLinRes = QuantumRadiometry.characterizeFromTwoPoints(nonLin1, nonLin2, 800, 100, 4.0)
        assertTrue(nonLinRes is QuantumRadiometry.PtcCharacterizationResult.Rejected)
    }

    @Test fun `characterizeFromTwoPoints rejects mismatched dark variance cross-check`() {
        val pt1 = QuantumRadiometry.PtcPoint(50_000_000L, 80.0, 0.08, 959.0, 8.0, 0.01, 0.0)
        val pt2 = QuantumRadiometry.PtcPoint(100_000_000L, 160.0, 0.16, 959.0, 16.0, 0.01, 0.0)
        // Slope g = 0.10, but darkVariance = 15.0 implies gDark = 1/160 = 0.00625 -> mismatch.
        val res = QuantumRadiometry.characterizeFromTwoPoints(
            pt1,
            pt2,
            calIso = 800,
            minIso = 100,
            pixelAreaUm2 = 4.0,
            darkVarianceDn2 = 15.0,
        )
        assertTrue(res is QuantumRadiometry.PtcCharacterizationResult.Rejected)
    }

    @Test fun `selectPtcIso and selectDailyOperatingPoint stay inside analog ceiling`() {
        assertEquals(800, QuantumRadiometry.selectPtcIso(minIso = 100, maxAnalogIso = 3200))
        assertEquals(400, QuantumRadiometry.selectPtcIso(minIso = 100, maxAnalogIso = 400))

        // Bright scene stays at base ISO
        val bright = QuantumRadiometry.selectDailyOperatingPoint(
            previewExposureNanos = 2_000_000L,
            previewIso = 100,
            minIso = 100,
            maxAnalogIso = 3200,
            minExposureNanos = 100_000L,
            maxExposureNanos = 2_000_000_000L,
            gainPerIso = 0.000125,
            pixelAreaUm2 = 4.634,
        )
        assertEquals(100, bright.iso)
        assertEquals(2_000_000L, bright.exposureNanos)

        // Indoor scene (> 30ms at base ISO) steps up to 8x analog ISO with >= 10ms flicker-safe floor
        val indoor = QuantumRadiometry.selectDailyOperatingPoint(
            previewExposureNanos = 72_000_000L,
            previewIso = 100,
            minIso = 100,
            maxAnalogIso = 3200,
            minExposureNanos = 100_000L,
            maxExposureNanos = 2_000_000_000L,
            gainPerIso = 0.000125,
            pixelAreaUm2 = 4.634,
        )
        assertEquals(800, indoor.iso)
        assertEquals(10_000_000L, indoor.exposureNanos)

        // Dim scene steps up to 8x analog ISO to avoid long handheld exposure
        val dim = QuantumRadiometry.selectDailyOperatingPoint(
            previewExposureNanos = 30_000_000L,
            previewIso = 2400,
            minIso = 100,
            maxAnalogIso = 3200,
            minExposureNanos = 100_000L,
            maxExposureNanos = 2_000_000_000L,
            gainPerIso = 0.000125,
            pixelAreaUm2 = 4.634,
        )
        assertEquals(800, dim.iso)
        assertEquals(90_000_000L, dim.exposureNanos)
    }

    @Test fun `evaluateRawFrame handles accept, adjust, too bright, and too dark`() {
        val minExp = 100_000L
        val maxExp = 1_500_000_000L

        assertEquals(
            QuantumRadiometry.RawRangeDecision.Accept,
            QuantumRadiometry.evaluateRawFrame(50_000_000L, 0.16, 0.0, 0.0, minExp, maxExp, attempt = 1),
        )

        val clipAdjust = QuantumRadiometry.evaluateRawFrame(50_000_000L, 0.80, 0.10, 0.0, minExp, maxExp, attempt = 1)
        assertTrue(clipAdjust is QuantumRadiometry.RawRangeDecision.Adjust)
        assertTrue((clipAdjust as QuantumRadiometry.RawRangeDecision.Adjust).nextExposureNanos < 50_000_000L)

        assertEquals(
            QuantumRadiometry.RawRangeDecision.TooBright,
            QuantumRadiometry.evaluateRawFrame(minExp, 0.85, 0.20, 0.0, minExp, maxExp, attempt = 1),
        )

        val darkAdjust = QuantumRadiometry.evaluateRawFrame(50_000_000L, 0.005, 0.0, 0.60, minExp, maxExp, attempt = 1)
        assertTrue(darkAdjust is QuantumRadiometry.RawRangeDecision.Adjust)
        assertTrue((darkAdjust as QuantumRadiometry.RawRangeDecision.Adjust).nextExposureNanos > 50_000_000L)

        assertEquals(
            QuantumRadiometry.RawRangeDecision.TooDark,
            QuantumRadiometry.evaluateRawFrame(maxExp, 0.002, 0.0, 0.80, minExp, maxExp, attempt = 1),
        )
    }

    @Test fun `clampCalibrationEv allows up to plus or minus 8 EV`() {
        assertEquals(6.5, QuantumRadiometry.clampCalibrationEv(6.5), 0.0)
        assertEquals(-8.0, QuantumRadiometry.clampCalibrationEv(-12.0), 0.0)
        assertEquals(8.0, QuantumRadiometry.clampCalibrationEv(12.0), 0.0)
        assertEquals(0.0, QuantumRadiometry.clampCalibrationEv(Double.NaN), 0.0)
    }
}
