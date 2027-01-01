package com.guangxia.filmtools.core

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * ISO-free quantum shot-noise radiometry math.
 *
 * Measures real photoelectrons per pixel via two-frame RAW temporal difference (Photon Transfer
 * Curve): for a linear CMOS sensor, mean signal scales as `mu = g * N_e` while temporal shot-noise
 * variance scales as `V = g^2 * N_e + V_read = g * mu + V_read`. Taking the slope `g = dV / dmu`
 * cancels read noise, quantization noise, and every OEM ISO / gain discrepancy.
 *
 * Once `g_perIso = g / calIso` is characterized once per camera (at a fixed analog ISO) and
 * persisted, every subsequent single-frame linear RAW measurement converts directly to scene
 * luminance and EV100 without ever trusting Android's reported ISO scale.
 */
object QuantumRadiometry {
    /**
     * Optical focal-plane factor at center of a modern multi-coated mobile lens:
     * q = (pi / 4) * T with T ≈ 0.88 at theta = 0 (no off-axis cos^4 falloff).
     */
    const val CENTER_LENS_Q = 0.69

    /**
     * Typical Bayer green-channel responsivity of modern BSI CMOS sensors (e- / (lux * s * um^2)).
     * Combined `CENTER_LENS_Q * SILICON_GREEN_KAPPA ≈ 2100`, validated within ~0.1–0.3 EV on
     * modern stacked BSI mobile sensors without external calibration.
     */
    const val SILICON_GREEN_KAPPA = 3050.0

    /** Trusted linear band of normalized RAW signal `meanGreen / (whiteLevel - blackLevel)`. */
    const val MIN_LINEAR_FRACTION = 0.015
    const val MAX_LINEAR_FRACTION = 0.55
    const val TARGET_LINEAR_FRACTION = 0.16
    const val MAX_SATURATED_FRACTION = 0.02
    const val MAX_DARK_FRACTION = 0.50

    /** Maximum lag-1 same-channel autocorrelation before declaring RAW spatially denoised. */
    const val MAX_CLEAN_RAW_RHO1 = 0.18

    /** Exposure time ceiling for base analog ISO before stepping up to the characterized analog ISO. */
    const val FAST_BASE_ISO_MAX_NANOS = 30_000_000L
    /** Minimum exposure at stepped-up analog ISO (10ms = 1 full 100Hz mains cycle to suppress indoor LED flicker). */
    const val FLICKER_SAFE_INDOOR_NANOS = 10_000_000L
    const val DAILY_MAX_EXPOSURE_NANOS = 1_500_000_000L
    const val PTC_MAX_EXPOSURE_NANOS = 1_000_000_000L
    const val DEFAULT_SEED_EXPOSURE_NANOS = 20_000_000L

    /** Calibration offset limits (EV). */
    const val MIN_CALIBRATION_EV = -8.0
    const val MAX_CALIBRATION_EV = 8.0
    const val SUNNY_16_EV100 = 15.0

    fun clampCalibrationEv(value: Double): Double =
        if (value.isFinite()) value.coerceIn(MIN_CALIBRATION_EV, MAX_CALIBRATION_EV) else 0.0

    /**
     * Converts real photoelectrons per RAW pixel into scene EV100 (ISO-free):
     *   E_fp = N_e / (SILICON_GREEN_KAPPA * pixelAreaUm2 * t)
     *   L    = E_fp * N^2 / CENTER_LENS_Q
     *   EV100 = log2(8 * L)
     */
    fun ev100FromElectrons(
        electronsPerPixel: Double,
        aperture: Double,
        exposureSeconds: Double,
        pixelAreaUm2: Double,
    ): Double {
        if (
            !electronsPerPixel.isFinite() || electronsPerPixel <= 0.0 ||
            !aperture.isFinite() || aperture <= 0.0 ||
            !exposureSeconds.isFinite() || exposureSeconds <= 0.0 ||
            !pixelAreaUm2.isFinite() || pixelAreaUm2 <= 0.0
        ) {
            return Double.NaN
        }
        return log2(
            8.0 * aperture * aperture * electronsPerPixel /
                (CENTER_LENS_Q * SILICON_GREEN_KAPPA * pixelAreaUm2 * exposureSeconds),
        )
    }

    /**
     * Converts a linear black-subtracted RAW green signal [meanGreenSignal] captured at [appliedIso]
     * into scene EV100 using the camera's characterized [gainPerIso] (DN / (e- * ISO)).
     */
    fun ev100FromRawSignal(
        meanGreenSignal: Double,
        gainPerIso: Double,
        appliedIso: Int,
        aperture: Double,
        exposureSeconds: Double,
        pixelAreaUm2: Double,
    ): Double {
        if (
            !meanGreenSignal.isFinite() || meanGreenSignal <= 0.0 ||
            !gainPerIso.isFinite() || gainPerIso <= 0.0 ||
            appliedIso <= 0
        ) {
            return Double.NaN
        }
        val gainDnPerElectron = gainPerIso * appliedIso.toDouble()
        val electrons = meanGreenSignal / gainDnPerElectron
        return ev100FromElectrons(electrons, aperture, exposureSeconds, pixelAreaUm2)
    }

    /** Implied physical ISO 12232 saturation speed at a given full-well electron capacity. */
    fun truePhysicalIsoSat(fullWellElectrons: Double, pixelAreaUm2: Double): Double {
        if (!fullWellElectrons.isFinite() || fullWellElectrons <= 0.0 || pixelAreaUm2 <= 0.0) {
            return Double.NaN
        }
        val hSatLuxSec = fullWellElectrons / (SILICON_GREEN_KAPPA * pixelAreaUm2)
        return 78.0 / hSatLuxSec
    }

    data class PtcPoint(
        val exposureNanos: Long,
        val meanSignalDn: Double,
        val normalizedSignal: Double,
        val fullRangeDn: Double,
        val varianceDn2: Double,
        val lag1Corr: Double,
        val saturatedFraction: Double,
    )

    sealed interface PtcCharacterizationResult {
        data class Success(
            val calIso: Int,
            val gainDnPerElectron: Double,
            val gainPerIso: Double,
            val fullWellAtCalIso: Double,
            val fullWellAtMinIso: Double,
            val trueBaseIsoSat: Double,
            val rho1: Double,
            val linearityRatio: Double,
        ) : PtcCharacterizationResult

        data class Rejected(val reason: String, val rho1: Double? = null) : PtcCharacterizationResult
    }

    /**
     * Derives the silicon conversion gain `g` (DN / e-) from two linear exposure points
     * (`pt1`, `pt2`, ideally 2x apart) at fixed analog ISO [calIso], rejecting cooked/denoised RAW
     * or non-linear capture failures.
     */
    fun characterizeFromTwoPoints(
        pt1: PtcPoint,
        pt2: PtcPoint,
        calIso: Int,
        minIso: Int,
        pixelAreaUm2: Double,
        darkVarianceDn2: Double? = null,
    ): PtcCharacterizationResult {
        if (calIso <= 0 || minIso <= 0 || pixelAreaUm2 <= 0.0) {
            return PtcCharacterizationResult.Rejected("invalid sensor geometry")
        }
        val maxRho1 = maxOf(abs(pt1.lag1Corr), abs(pt2.lag1Corr))
        if (maxRho1 > MAX_CLEAN_RAW_RHO1) {
            return PtcCharacterizationResult.Rejected(
                "RAW appears spatially denoised (rho1=${String.format("%.3f", maxRho1)})",
                rho1 = maxRho1,
            )
        }
        if (pt1.saturatedFraction > MAX_SATURATED_FRACTION || pt2.saturatedFraction > MAX_SATURATED_FRACTION) {
            return PtcCharacterizationResult.Rejected("RAW saturated during PTC", rho1 = maxRho1)
        }
        val dMu = pt2.meanSignalDn - pt1.meanSignalDn
        val dVar = pt2.varianceDn2 - pt1.varianceDn2
        if (!dMu.isFinite() || !dVar.isFinite() || abs(dMu) < 8.0) {
            return PtcCharacterizationResult.Rejected("insufficient signal delta ($dMu DN)", rho1 = maxRho1)
        }
        val expectedExpRatio = pt2.exposureNanos.toDouble() / pt1.exposureNanos.toDouble().coerceAtLeast(1.0)
        val actualSigRatio = pt2.meanSignalDn / pt1.meanSignalDn.coerceAtLeast(1e-6)
        val linearityRatio = actualSigRatio / expectedExpRatio
        if (!linearityRatio.isFinite() || linearityRatio !in 0.80..1.25) {
            return PtcCharacterizationResult.Rejected(
                "non-linear RAW response (ratio=${String.format("%.3f", linearityRatio)})",
                rho1 = maxRho1,
            )
        }

        val gSlope = dVar / dMu
        if (!gSlope.isFinite() || gSlope <= 1e-5 || gSlope > 10.0) {
            return PtcCharacterizationResult.Rejected("invalid PTC gain slope ($gSlope)", rho1 = maxRho1)
        }

        // Cross-check against dark-subtracted single-point gain if dark variance was measured.
        if (darkVarianceDn2 != null && darkVarianceDn2.isFinite() && pt2.meanSignalDn > 10.0) {
            val gDark = (pt2.varianceDn2 - darkVarianceDn2) / pt2.meanSignalDn
            if (gDark.isFinite() && gDark > 0.0) {
                val ratio = gSlope / gDark
                if (ratio !in 0.55..1.85) {
                    return PtcCharacterizationResult.Rejected(
                        "PTC slope vs dark-sub mismatch (slope=$gSlope, dark=$gDark)",
                        rho1 = maxRho1,
                    )
                }
            }
        }

        val gainPerIso = gSlope / calIso.toDouble()
        val fullRange = pt2.fullRangeDn.coerceAtLeast(1.0)
        val fullWellAtCalIso = fullRange / gSlope
        val fullWellAtMinIso = fullRange / (gainPerIso * minIso.toDouble())
        val trueBaseIsoSat = truePhysicalIsoSat(fullWellAtMinIso, pixelAreaUm2)
        return PtcCharacterizationResult.Success(
            calIso = calIso,
            gainDnPerElectron = gSlope,
            gainPerIso = gainPerIso,
            fullWellAtCalIso = fullWellAtCalIso,
            fullWellAtMinIso = fullWellAtMinIso,
            trueBaseIsoSat = trueBaseIsoSat,
            rho1 = maxRho1,
            linearityRatio = linearityRatio,
        )
    }

    /** Chooses a fast, quantization-free analog ISO for one-time PTC self-characterization. */
    fun selectPtcIso(minIso: Int, maxAnalogIso: Int): Int {
        val base = minIso.coerceAtLeast(1)
        val ceiling = maxAnalogIso.coerceAtLeast(base)
        return (base * 8).coerceIn(base, ceiling)
    }

    data class OperatingPoint(val iso: Int, val exposureNanos: Long)

    /**
     * Picks the starting (ISO, exposureNanos) for a daily linear RAW measurement.
     * Uses [minIso] in bright/normal light, and steps to [highAnalogIso] (typically 8x minIso,
     * still strictly analog) in dim scenes to keep handheld exposures snappy (~15–400ms).
     */
    fun selectDailyOperatingPoint(
        previewExposureNanos: Long?,
        previewIso: Int?,
        minIso: Int,
        maxAnalogIso: Int,
        minExposureNanos: Long,
        maxExposureNanos: Long,
        gainPerIso: Double?,
        pixelAreaUm2: Double?,
    ): OperatingPoint {
        val baseIso = minIso.coerceAtLeast(1)
        val highAnalogIso = selectPtcIso(baseIso, maxAnalogIso)
        // Estimate exposure needed at baseIso to land near TARGET_LINEAR_FRACTION (16%).
        // If we know the true physical speed vs nominal ISO, adjust the AE seed accordingly so
        // the very first RAW frame lands inside the linear sweet spot!
        val nominalSeedNanos = if (
            previewExposureNanos != null && previewExposureNanos > 0L &&
            previewIso != null && previewIso > 0
        ) {
            previewExposureNanos.toDouble() * previewIso.toDouble() / baseIso.toDouble()
        } else {
            DEFAULT_SEED_EXPOSURE_NANOS.toDouble()
        }

        val cappedMax = DAILY_MAX_EXPOSURE_NANOS.coerceAtMost(maxExposureNanos).coerceAtLeast(minExposureNanos)
        if (nominalSeedNanos <= FAST_BASE_ISO_MAX_NANOS.toDouble() || highAnalogIso <= baseIso) {
            return OperatingPoint(
                iso = baseIso,
                exposureNanos = nominalSeedNanos.roundToLong().coerceIn(minExposureNanos, cappedMax),
            )
        }
        val highSeedNanos = nominalSeedNanos * baseIso.toDouble() / highAnalogIso.toDouble()
        val flickerSafeFloor = FLICKER_SAFE_INDOOR_NANOS.coerceIn(minExposureNanos, cappedMax)
        return OperatingPoint(
            iso = highAnalogIso,
            exposureNanos = highSeedNanos.roundToLong().coerceIn(flickerSafeFloor, cappedMax),
        )
    }

    sealed interface RawRangeDecision {
        data object Accept : RawRangeDecision
        data class Adjust(val nextExposureNanos: Long) : RawRangeDecision
        data object TooBright : RawRangeDecision
        data object TooDark : RawRangeDecision
        data class Invalid(val reason: String) : RawRangeDecision
    }

    fun evaluateRawFrame(
        exposureNanos: Long,
        normalizedSignal: Double,
        saturatedFraction: Double,
        darkFraction: Double,
        minExposureNanos: Long,
        maxExposureNanos: Long,
        attempt: Int,
        maxAttempts: Int = 3,
    ): RawRangeDecision {
        if (!normalizedSignal.isFinite() || !saturatedFraction.isFinite() || !darkFraction.isFinite()) {
            return RawRangeDecision.Invalid("non-finite RAW stats")
        }
        if (exposureNanos <= 0L) {
            return RawRangeDecision.Invalid("non-positive exposure")
        }
        val atMin = exposureNanos <= (minExposureNanos * 1.05).roundToLong().coerceAtLeast(minExposureNanos)
        val atMax = exposureNanos >= (maxExposureNanos * 0.95).roundToLong().coerceAtMost(maxExposureNanos)

        if (saturatedFraction > MAX_SATURATED_FRACTION || normalizedSignal > MAX_LINEAR_FRACTION) {
            if (atMin) return RawRangeDecision.TooBright
            if (attempt >= maxAttempts) {
                return if (saturatedFraction <= MAX_SATURATED_FRACTION && normalizedSignal < 0.75) {
                    RawRangeDecision.Accept
                } else {
                    RawRangeDecision.TooBright
                }
            }
            val scale = when {
                saturatedFraction > 0.25 -> 0.125
                normalizedSignal > MAX_LINEAR_FRACTION -> (TARGET_LINEAR_FRACTION / normalizedSignal).coerceIn(0.125, 0.5)
                else -> 0.25
            }
            val next = (exposureNanos * scale).roundToLong().coerceIn(minExposureNanos, maxExposureNanos)
            return if (next >= exposureNanos) RawRangeDecision.TooBright else RawRangeDecision.Adjust(next)
        }

        if (normalizedSignal < MIN_LINEAR_FRACTION || darkFraction > MAX_DARK_FRACTION) {
            if (atMax) return RawRangeDecision.TooDark
            if (attempt >= maxAttempts) {
                return if (normalizedSignal >= 0.005 && darkFraction <= 0.75) {
                    RawRangeDecision.Accept
                } else {
                    RawRangeDecision.TooDark
                }
            }
            val scale = if (normalizedSignal > 1e-4) {
                (TARGET_LINEAR_FRACTION / normalizedSignal).coerceIn(2.0, 14.0)
            } else {
                8.0
            }
            val next = (exposureNanos * scale).roundToLong().coerceIn(minExposureNanos, maxExposureNanos)
            return if (next <= exposureNanos) RawRangeDecision.TooDark else RawRangeDecision.Adjust(next)
        }

        return RawRangeDecision.Accept
    }

    /** Ambient light lux -> EV100 (optional helper). */
    fun ambientLuxToEv100(lux: Double): Double =
        if (lux > 0.0 && lux.isFinite()) log2(lux / 2.5) else Double.NaN

    fun targetReflectedEv100(incidentEv100: Double, reflectance: Double): Double =
        if (reflectance > 0.0 && reflectance.isFinite() && incidentEv100.isFinite()) {
            incidentEv100 + log2(20.0 * reflectance / Math.PI)
        } else {
            Double.NaN
        }

    const val GRAY_CARD_REFLECTANCE = 0.18
    const val WHITE_PAPER_REFLECTANCE = 0.85
}

private fun log2(value: Double): Double = ln(value) / ln(2.0)
