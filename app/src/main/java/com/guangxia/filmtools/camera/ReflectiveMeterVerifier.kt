package com.guangxia.filmtools.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.os.Build
import androidx.annotation.RequiresApi
import com.guangxia.filmtools.core.ExposureCalculator
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max

data class ReflectiveMeterReading(
    val cameraId: String,
    val aperture: Double,
    val exposureSeconds: Double,
    val sensitivity: Int,
    val sceneEv100: Double,
    val aeTargetY: Double,
    val stabilitySpreadStops: Double,
    val timestampDeltaNanos: Long,
)

/** One camera frame whose AE metadata and luma sample share the same sensor timestamp. */
internal data class ReflectiveSample(
    val timestampNanos: Long,
    val aperture: Double,
    val exposureNanos: Long,
    val sensitivity: Int,
    val postRawBoost: Int?,
    val aeState: Int?,
    val aePriorityMode: Int?,
    val averageY: Double,
    val timestampDeltaNanos: Long,
)

internal sealed interface ReflectiveVerdict {
    /** Either not enough stable frames yet, or this frame failed the contract. */
    data object Pending : ReflectiveVerdict

    data class Complete(val reading: ReflectiveMeterReading) : ReflectiveVerdict
}

/**
 * Acceptance logic for the Android 16 sensitivity-priority AE contract.
 *
 * This holds no camera resources. A live capture session feeds it frames paired by sensor
 * timestamp, so a verified reading costs no extra camera open/close cycle and never tears
 * down the preview.
 *
 * Processed YUV and RAW values are never treated as an uncalibrated absolute-light standard;
 * the reading is derived from the reported exposure triangle only, and only after the device
 * confirms it honored the fixed sensitivity under the standard priority mode.
 */
internal class ReflectiveMeterVerifier(
    private val cameraId: String,
    private val requestedSensitivity: Int,
    private val postRawBoostMustBeFixed: Boolean,
    private val requiredSamples: Int = REQUIRED_SAMPLES,
) {
    private val samples = ArrayList<ReflectiveSample>()

    /** How many contract-satisfying frames the current stability window holds. */
    val stableSampleCount: Int get() = samples.size

    fun reset() = samples.clear()

    fun accept(sample: ReflectiveSample): ReflectiveVerdict {
        if (!isUsable(sample)) return ReflectiveVerdict.Pending
        samples += sample
        while (samples.size > requiredSamples) samples.removeAt(0)
        if (samples.size < requiredSamples) return ReflectiveVerdict.Pending
        if (ySpreadStops(samples) > MAX_Y_SPREAD_STOPS) return ReflectiveVerdict.Pending
        val readings = samples.map { candidate ->
            ExposureCalculator.ev100(
                candidate.aperture,
                candidate.exposureNanos / NANOS_PER_SECOND,
                effectiveSensitivity(candidate.sensitivity, candidate.postRawBoost),
            ) to candidate
        }.sortedBy { it.first }
        val evSpread = readings.last().first - readings.first().first
        if (evSpread > MAX_RESULT_EV_SPREAD_STOPS) return ReflectiveVerdict.Pending
        val (ev100, selected) = readings[readings.size / 2]
        return ReflectiveVerdict.Complete(
            ReflectiveMeterReading(
                cameraId = cameraId,
                aperture = selected.aperture,
                exposureSeconds = selected.exposureNanos / NANOS_PER_SECOND,
                sensitivity = effectiveSensitivity(selected.sensitivity, selected.postRawBoost),
                sceneEv100 = ev100,
                aeTargetY = samples.map { it.averageY }.sorted()[samples.size / 2],
                stabilitySpreadStops = max(evSpread, ySpreadStops(samples)),
                timestampDeltaNanos = selected.timestampDeltaNanos,
            ),
        )
    }

    private fun isUsable(sample: ReflectiveSample): Boolean =
        isAeStateUsable(sample.aeState) &&
            sample.averageY.isFinite() && sample.averageY > MIN_VALID_Y &&
            sample.aePriorityMode == AE_SENSITIVITY_PRIORITY &&
            sensitivityWasHonored(requestedSensitivity, sample.sensitivity) &&
            (!postRawBoostMustBeFixed || (sample.postRawBoost ?: 100) in 90..110)

    private fun ySpreadStops(values: List<ReflectiveSample>): Double {
        val y = values.map { it.averageY }.filter { it.isFinite() && it > 0.0 }
        if (y.isEmpty()) return Double.POSITIVE_INFINITY
        return abs(log2(y.max() / y.min()))
    }

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000.0
        const val REQUIRED_SAMPLES = 3
        const val MIN_VALID_Y = 4.0
        const val MAX_Y_SPREAD_STOPS = 0.12
        const val MAX_RESULT_EV_SPREAD_STOPS = 0.25
    }
}

/** Everything a live session needs to run a verified reflective measurement. */
internal data class VerifiedMeterConfig(
    val priorityConfig: AeSensitivityPriorityConfig,
    val fixedSensitivity: Int,
    val postRawBoostCanBeFixed: Boolean,
)

internal fun verifiedMeterConfig(chars: CameraCharacteristics): VerifiedMeterConfig? {
    val modes = availableAePriorityModes(chars)
    val priority = aeSensitivityPriorityConfig(chars, modes) ?: return null
    val sensitivityRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        ?: return null
    val postRawBoostCanBeFixed = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
        chars.get(CameraCharacteristics.CONTROL_POST_RAW_SENSITIVITY_BOOST_RANGE)?.contains(100) == true
    return VerifiedMeterConfig(
        priorityConfig = priority,
        fixedSensitivity = 100.coerceIn(sensitivityRange.lower, sensitivityRange.upper),
        postRawBoostCanBeFixed = postRawBoostCanBeFixed,
    )
}

internal data class AeSensitivityPriorityConfig(
    val requestKey: CaptureRequest.Key<Int>,
    val resultKey: CaptureResult.Key<Int>,
)

private fun availableAePriorityModes(chars: CameraCharacteristics): IntArray {
    if (Build.VERSION.SDK_INT < 36) return intArrayOf()
    return chars.getSafely(aeAvailablePriorityModesKey()) ?: intArrayOf()
}

private fun aeSensitivityPriorityConfig(
    chars: CameraCharacteristics,
    modes: IntArray = availableAePriorityModes(chars),
): AeSensitivityPriorityConfig? {
    if (Build.VERSION.SDK_INT < 36 || AE_SENSITIVITY_PRIORITY !in modes) return null
    val requestKey = aePriorityRequestKey()
    val resultKey = aePriorityResultKey()
    val requestAvailable = chars.availableCaptureRequestKeys.orEmpty().any { it.name == requestKey.name }
    val resultAvailable = chars.availableCaptureResultKeys.orEmpty().any { it.name == resultKey.name }
    return if (requestAvailable && resultAvailable) {
        AeSensitivityPriorityConfig(requestKey, resultKey)
    } else {
        null
    }
}

@RequiresApi(29)
private fun aeAvailablePriorityModesKey() = CameraCharacteristics.Key(
    "android.control.aeAvailablePriorityModes",
    IntArray::class.java,
)

@RequiresApi(29)
private fun aePriorityRequestKey() = CaptureRequest.Key(
    "android.control.aePriorityMode",
    Int::class.java,
)

@RequiresApi(29)
private fun aePriorityResultKey() = CaptureResult.Key(
    "android.control.aePriorityMode",
    Int::class.java,
)

internal fun <T> CameraCharacteristics.getSafely(key: CameraCharacteristics.Key<T>): T? =
    runCatching { get(key) }.getOrNull()

internal fun <T> CaptureResult.getSafely(key: CaptureResult.Key<T>): T? =
    runCatching { get(key) }.getOrNull()

internal fun sensitivityWasHonored(requestedIso: Int, actualIso: Int): Boolean {
    if (requestedIso <= 0 || actualIso <= 0) return false
    return abs(log2(actualIso.toDouble() / requestedIso)) <= 0.10
}

internal fun effectiveSensitivity(sensorSensitivity: Int, postRawBoost: Int?): Int =
    (sensorSensitivity * ((postRawBoost ?: 100) / 100.0)).toInt().coerceAtLeast(1)

internal fun isAeStateUsable(state: Int?): Boolean = state == null ||
    state == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
    state == CaptureResult.CONTROL_AE_STATE_LOCKED ||
    state == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED

/** Value of `android.control.aePriorityMode` meaning "sensitivity has priority". */
internal const val AE_SENSITIVITY_PRIORITY = 1

private fun log2(value: Double): Double = ln(value) / ln(2.0)
