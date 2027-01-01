package com.guangxia.filmtools.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Surface
import com.guangxia.filmtools.core.MeteringMode
import com.guangxia.filmtools.core.QuantumRadiometry
import com.guangxia.filmtools.core.ReadingStatus
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Persisted silicon conversion-gain profile obtained from one-time two-frame RAW PTC. */
data class SavedPtcProfile(
    val cameraId: String,
    val gainPerIso: Double,
    val calIso: Int,
    val fullWellAtMinIso: Double,
    val trueBaseIsoSat: Double,
    val rho1: Double,
    val pixelAreaUm2: Double,
) {
    fun isValidFor(targetCameraId: String): Boolean =
        cameraId == targetCameraId &&
            gainPerIso.isFinite() && gainPerIso > 0.0 &&
            pixelAreaUm2.isFinite() && pixelAreaUm2 > 0.0
}

/** Static RAW hardware capabilities for a camera lens. */
internal data class RawHardwareProfile(
    val cameraId: String,
    val aperture: Double,
    val sensorOrientation: Int,
    val rawSize: Size,
    val previewSize: Size,
    val yuvSize: Size,
    val activeArraySize: Rect?,
    val pixelAreaUm2: Double,
    val cfa: Int,
    val whiteLevel: Double,
    val staticBlackLevels: DoubleArray,
    val minIso: Int,
    val maxIso: Int,
    val maxAnalogIso: Int,
    val minExposureNanos: Long,
    val maxExposureNanos: Long,
    val supportsAwbLock: Boolean,
    val supportsAeLock: Boolean,
    val supportsPostRawBoost: Boolean,
    val maxAeRegions: Int,
    val supportsContinuousAf: Boolean,
)

data class QuantumRawMeasurement(
    val cameraId: String,
    val aperture: Double,
    val exposureSeconds: Double,
    val appliedIso: Int,
    val baseEv100: Double,
    val status: ReadingStatus,
    val meanSignalDn: Double,
    val normalizedSignal: Double,
    val electronsPerPixel: Double,
    val gainDnPerElectron: Double,
    val rho1: Double,
    val saturatedFraction: Double,
    val framesUsed: Int,
    val elapsedMs: Long,
    val newPtcProfile: SavedPtcProfile? = null,
)

internal sealed interface RawMeasureOutcome {
    data class Measured(val reading: QuantumRawMeasurement) : RawMeasureOutcome
    data class PtcRejected(val reason: String, val rho1: Double?) : RawMeasureOutcome
    data class Failed(val reason: String) : RawMeasureOutcome
}

/**
 * Dedicated Camera2 manual RAW radiometry & two-frame PTC engine.
 *
 * Uses the exact same repeating-preview RAW+YUV session proven on real Android hardware
 * (`NOISE_REDUCTION_MODE_OFF`, `HOT_PIXEL_MODE_OFF`, `CONTROL_AE_MODE_OFF`) so OEMs cannot
 * inject AE jumps, ADRC, or tone-curve drift into the measurement.
 */
internal object ShotNoiseRawMeter {
    private const val TAG = "GuangXiaMeter"
    private const val PATCH_SIZE = 256
    private const val MIN_FRAME_DURATION_NANOS = 33_333_333L
    private const val SETTLE_SLEEP_MS = 60L

    fun findPrimaryBackRawProfile(context: Context): RawHardwareProfile? = runCatching {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        for (cameraId in manager.cameraIdList) {
            val chars = manager.getCameraCharacteristics(cameraId)
            val facing = chars.get(CameraCharacteristics.LENS_FACING)
            if (facing == CameraCharacteristics.LENS_FACING_BACK) {
                val profile = probeHardwareProfile(context, cameraId)
                if (profile != null) return@runCatching profile
            }
        }
        null
    }.getOrNull()

    internal fun selectMatchingPreviewSize(
        candidates: List<Pair<Int, Int>>,
        rawWidth: Int,
        rawHeight: Int,
        maxLongEdge: Int = 1920,
    ): Pair<Int, Int> {
        if (candidates.isEmpty()) return 1440 to 1080
        val targetAspect = rawWidth.toDouble() / rawHeight.coerceAtLeast(1).toDouble()
        val bounded = candidates.filter { max(it.first, it.second) <= maxLongEdge && min(it.first, it.second) >= 480 }
            .ifEmpty { candidates }
        return bounded.minWith(
            compareBy<Pair<Int, Int>>(
                { abs(it.first.toDouble() / it.second.coerceAtLeast(1).toDouble() - targetAspect) },
                { abs(max(it.first, it.second) - 1280) },
            ),
        )
    }

    fun probeHardwareProfile(context: Context, cameraId: String): RawHardwareProfile? = runCatching {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val chars = manager.getCameraCharacteristics(cameraId)
        val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: return null
        val aeModes = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES) ?: return null
        if (
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR !in caps ||
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW !in caps ||
            CameraMetadata.CONTROL_AE_MODE_OFF !in aeModes
        ) {
            return null
        }

        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
        val rawSize = map.getOutputSizes(ImageFormat.RAW_SENSOR)?.firstOrNull() ?: return null
        val previewCandidates = map.getOutputSizes(SurfaceTexture::class.java)
            ?.map { it.width to it.height }
            .orEmpty()
        val (prevW, prevH) = selectMatchingPreviewSize(previewCandidates, rawSize.width, rawSize.height)
        val previewSize = Size(prevW, prevH)
        val yuvSizes = map.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
        val yuvSize = yuvSizes.firstOrNull { it.width == 640 && it.height == 480 }
            ?: yuvSizes.minByOrNull { it.width * it.height }
            ?: Size(640, 480)

        val physSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
        if (physSize.width <= 0f || physSize.height <= 0f) return null
        val pixelArray = chars.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
        val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val activePhysW = if (pixelArray != null && activeArray != null && pixelArray.width > 0) {
            physSize.width.toDouble() * activeArray.width().toDouble() / pixelArray.width.toDouble()
        } else {
            physSize.width.toDouble()
        }
        val activePhysH = if (pixelArray != null && activeArray != null && pixelArray.height > 0) {
            physSize.height.toDouble() * activeArray.height().toDouble() / pixelArray.height.toDouble()
        } else {
            physSize.height.toDouble()
        }
        val pixelAreaUm2 = (activePhysW * activePhysH * 1_000_000.0) /
            (rawSize.width.toDouble() * rawSize.height.toDouble())
        if (!pixelAreaUm2.isFinite() || pixelAreaUm2 <= 0.0) return null

        val whiteLevel = (chars.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 0).toDouble()
        if (whiteLevel <= 0.0) return null

        val sensitivityRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) ?: return null
        val exposureRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) ?: return null
        val aperture = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)
            ?.firstOrNull()?.takeIf { it > 0f }?.toDouble() ?: return null

        val minIso = sensitivityRange.lower.coerceAtLeast(1)
        val maxIso = sensitivityRange.upper.coerceAtLeast(minIso)
        val maxAnalogIso = (chars.get(CameraCharacteristics.SENSOR_MAX_ANALOG_SENSITIVITY) ?: maxIso)
            .coerceIn(minIso, maxIso)
        val blackPattern = chars.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)
        val staticBlacks = if (blackPattern != null) {
            doubleArrayOf(
                blackPattern.getOffsetForIndex(0, 0).toDouble(),
                blackPattern.getOffsetForIndex(1, 0).toDouble(),
                blackPattern.getOffsetForIndex(0, 1).toDouble(),
                blackPattern.getOffsetForIndex(1, 1).toDouble(),
            )
        } else {
            DoubleArray(4) { 0.0 }
        }
        val cfa = chars.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)
            ?: CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB
        val supportsAwbLock = chars.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true
        val supportsAeLock = chars.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true
        val supportsPostRawBoost = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
            chars.get(CameraCharacteristics.CONTROL_POST_RAW_SENSITIVITY_BOOST_RANGE)?.contains(100) == true
        val maxAeRegions = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
        val afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
        val supportsContinuousAf = CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE in afModes
        val orientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

        RawHardwareProfile(
            cameraId = cameraId,
            aperture = aperture,
            sensorOrientation = orientation,
            rawSize = rawSize,
            previewSize = previewSize,
            yuvSize = yuvSize,
            activeArraySize = activeArray,
            pixelAreaUm2 = pixelAreaUm2,
            cfa = cfa,
            whiteLevel = whiteLevel,
            staticBlackLevels = staticBlacks,
            minIso = minIso,
            maxIso = maxIso,
            maxAnalogIso = maxAnalogIso,
            minExposureNanos = exposureRange.lower.coerceAtLeast(1L),
            maxExposureNanos = exposureRange.upper.coerceAtLeast(exposureRange.lower + 1L),
            supportsAwbLock = supportsAwbLock,
            supportsAeLock = supportsAeLock,
            supportsPostRawBoost = supportsPostRawBoost,
            maxAeRegions = maxAeRegions,
            supportsContinuousAf = supportsContinuousAf,
        )
    }.getOrNull()

    @SuppressLint("MissingPermission")
    fun measure(
        context: Context,
        profile: RawHardwareProfile,
        savedPtc: SavedPtcProfile?,
        forceRecalibratePtc: Boolean,
        mode: MeteringMode,
        exposurePointX: Float,
        exposurePointY: Float,
        viewWidth: Int,
        viewHeight: Int,
        displayRotationDegrees: Int,
        previewSeedExposureNanos: Long?,
        previewSeedIso: Int?,
    ): RawMeasureOutcome {
        val startNanos = SystemClock.elapsedRealtimeNanos()
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val thread = HandlerThread("GuangXia-ShotNoiseRaw").apply { start() }
        val handler = Handler(thread.looper)
        val rawReader = ImageReader.newInstance(
            profile.rawSize.width,
            profile.rawSize.height,
            ImageFormat.RAW_SENSOR,
            4,
        )
        val yuvReader = ImageReader.newInstance(
            profile.yuvSize.width,
            profile.yuvSize.height,
            ImageFormat.YUV_420_888,
            2,
        )
        val frameGrabber = RawFrameGrabber(PATCH_SIZE)
        rawReader.setOnImageAvailableListener({ r -> frameGrabber.consume(r) }, handler)
        yuvReader.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.close() }, handler)

        var device: CameraDevice? = null
        var session: CameraCaptureSession? = null
        try {
            device = openCameraWithRetry(manager, profile.cameraId, handler)
            session = createSession(device, listOf(rawReader.surface, yuvReader.surface), handler)
            val driver = SessionDriver(
                device = device,
                session = session,
                handler = handler,
                profile = profile,
                surfaces = listOf(rawReader.surface, yuvReader.surface),
            )

            var activePtc = savedPtc?.takeIf { it.isValidFor(profile.cameraId) && !forceRecalibratePtc }
            var newlyComputedPtc: SavedPtcProfile? = null
            var totalFrames = 0

            // Step A: Run one-time two-exposure PTC characterization if not yet saved (or requested).
            if (activePtc == null) {
                val ptcOutcome = runPtcCharacterization(
                    driver = driver,
                    grabber = frameGrabber,
                    profile = profile,
                    previewSeedExposureNanos = previewSeedExposureNanos,
                    previewSeedIso = previewSeedIso,
                )
                when (ptcOutcome) {
                    is PtcRunOutcome.Success -> {
                        activePtc = ptcOutcome.profile
                        newlyComputedPtc = ptcOutcome.profile
                        totalFrames += ptcOutcome.framesUsed
                    }
                    is PtcRunOutcome.Rejected -> {
                        return RawMeasureOutcome.PtcRejected(ptcOutcome.reason, ptcOutcome.rho1)
                    }
                    is PtcRunOutcome.Failed -> {
                        return RawMeasureOutcome.Failed(ptcOutcome.reason)
                    }
                }
            }

            // Step B: Fast linear RAW ROI photometry using the characterized hardware gain.
            val rotationDegrees = (profile.sensorOrientation - displayRotationDegrees + 360) % 360
            val roi = RawFrameAnalyzer.displayPointToSensorRect(
                pointX = exposurePointX,
                pointY = exposurePointY,
                viewWidth = viewWidth,
                viewHeight = viewHeight,
                sensorWidth = profile.rawSize.width,
                sensorHeight = profile.rawSize.height,
                rotationDegrees = rotationDegrees,
                mode = mode,
            )

            val highAnalogIso = QuantumRadiometry.selectPtcIso(profile.minIso, profile.maxAnalogIso)
            val maxDailyExp = min(profile.maxExposureNanos, QuantumRadiometry.DAILY_MAX_EXPOSURE_NANOS)
            val initial = QuantumRadiometry.selectDailyOperatingPoint(
                previewExposureNanos = previewSeedExposureNanos,
                previewIso = previewSeedIso,
                minIso = profile.minIso,
                maxAnalogIso = profile.maxAnalogIso,
                minExposureNanos = profile.minExposureNanos,
                maxExposureNanos = maxDailyExp,
                gainPerIso = activePtc.gainPerIso,
                pixelAreaUm2 = profile.pixelAreaUm2,
            )

            var currentIso = initial.iso
            var currentExpNanos = initial.exposureNanos
            var isoStepped = false

            for (attempt in 1..4) {
                val applied = driver.hold(currentIso, currentExpNanos, requiredResults = 2)
                    ?: return RawMeasureOutcome.Failed("no CaptureResult during RAW metering")
                if (applied.aeMode != CameraMetadata.CONTROL_AE_MODE_OFF) {
                    return RawMeasureOutcome.Failed("HAL ignored AE_MODE_OFF (aeMode=${applied.aeMode})")
                }
                val blacks = applied.dynamicBlackLevels ?: profile.staticBlackLevels
                val stats = frameGrabber.captureRoiStats(
                    roi = roi,
                    whiteLevel = profile.whiteLevel,
                    blackLevels = blacks,
                    cfa = profile.cfa,
                    timeoutMillis = max(2_500L, applied.exposureNanos / 1_000_000L * 3 + 1_500L),
                ) ?: return RawMeasureOutcome.Failed("timed out waiting for RAW frame")
                totalFrames += 1

                val decision = QuantumRadiometry.evaluateRawFrame(
                    exposureNanos = applied.exposureNanos,
                    normalizedSignal = stats.normalizedSignal,
                    saturatedFraction = stats.saturatedFraction,
                    darkFraction = stats.darkFraction,
                    minExposureNanos = profile.minExposureNanos,
                    maxExposureNanos = maxDailyExp,
                    attempt = attempt,
                    maxAttempts = 4,
                )

                val elapsedMs = (SystemClock.elapsedRealtimeNanos() - startNanos) / 1_000_000L
                val gainDnPerE = activePtc.gainPerIso * applied.iso.toDouble()
                val electrons = stats.meanGreenSignal / gainDnPerE

                when (decision) {
                    is QuantumRadiometry.RawRangeDecision.Accept -> {
                        val baseEv100 = QuantumRadiometry.ev100FromElectrons(
                            electronsPerPixel = electrons,
                            aperture = applied.aperture,
                            exposureSeconds = applied.exposureNanos / 1_000_000_000.0,
                            pixelAreaUm2 = profile.pixelAreaUm2,
                        )
                        if (!baseEv100.isFinite()) {
                            return RawMeasureOutcome.Failed("computed non-finite EV")
                        }
                        return RawMeasureOutcome.Measured(
                            QuantumRawMeasurement(
                                cameraId = profile.cameraId,
                                aperture = applied.aperture,
                                exposureSeconds = applied.exposureNanos / 1_000_000_000.0,
                                appliedIso = applied.iso,
                                baseEv100 = baseEv100,
                                status = ReadingStatus.NORMAL,
                                meanSignalDn = stats.meanGreenSignal,
                                normalizedSignal = stats.normalizedSignal,
                                electronsPerPixel = electrons,
                                gainDnPerElectron = gainDnPerE,
                                rho1 = activePtc.rho1,
                                saturatedFraction = stats.saturatedFraction,
                                framesUsed = totalFrames,
                                elapsedMs = elapsedMs,
                                newPtcProfile = newlyComputedPtc,
                            ),
                        )
                    }
                    is QuantumRadiometry.RawRangeDecision.Adjust -> {
                        currentExpNanos = decision.nextExposureNanos
                    }
                    QuantumRadiometry.RawRangeDecision.TooBright -> {
                        if (!isoStepped && currentIso > profile.minIso) {
                            isoStepped = true
                            currentIso = profile.minIso
                            currentExpNanos = 2_000_000L.coerceIn(profile.minExposureNanos, maxDailyExp)
                        } else {
                            return RawMeasureOutcome.Measured(
                                QuantumRawMeasurement(
                                    cameraId = profile.cameraId,
                                    aperture = applied.aperture,
                                    exposureSeconds = applied.exposureNanos / 1_000_000_000.0,
                                    appliedIso = applied.iso,
                                    baseEv100 = Double.NaN,
                                    status = ReadingStatus.TOO_BRIGHT,
                                    meanSignalDn = stats.meanGreenSignal,
                                    normalizedSignal = stats.normalizedSignal,
                                    electronsPerPixel = electrons,
                                    gainDnPerElectron = gainDnPerE,
                                    rho1 = activePtc.rho1,
                                    saturatedFraction = stats.saturatedFraction,
                                    framesUsed = totalFrames,
                                    elapsedMs = elapsedMs,
                                    newPtcProfile = newlyComputedPtc,
                                ),
                            )
                        }
                    }
                    QuantumRadiometry.RawRangeDecision.TooDark -> {
                        if (!isoStepped && currentIso < highAnalogIso) {
                            isoStepped = true
                            currentIso = highAnalogIso
                            currentExpNanos = 100_000_000L.coerceIn(profile.minExposureNanos, maxDailyExp)
                        } else {
                            return RawMeasureOutcome.Measured(
                                QuantumRawMeasurement(
                                    cameraId = profile.cameraId,
                                    aperture = applied.aperture,
                                    exposureSeconds = applied.exposureNanos / 1_000_000_000.0,
                                    appliedIso = applied.iso,
                                    baseEv100 = Double.NaN,
                                    status = ReadingStatus.TOO_DARK,
                                    meanSignalDn = stats.meanGreenSignal,
                                    normalizedSignal = stats.normalizedSignal,
                                    electronsPerPixel = electrons,
                                    gainDnPerElectron = gainDnPerE,
                                    rho1 = activePtc.rho1,
                                    saturatedFraction = stats.saturatedFraction,
                                    framesUsed = totalFrames,
                                    elapsedMs = elapsedMs,
                                    newPtcProfile = newlyComputedPtc,
                                ),
                            )
                        }
                    }
                    is QuantumRadiometry.RawRangeDecision.Invalid -> {
                        return RawMeasureOutcome.Failed(decision.reason)
                    }
                }
            }
            return RawMeasureOutcome.Failed("RAW auto-range did not settle within 4 attempts")
        } catch (t: Throwable) {
            Log.w(TAG, "ShotNoiseRawMeter failed: ${t.javaClass.simpleName}: ${t.message}")
            return RawMeasureOutcome.Failed("${t.javaClass.simpleName}: ${t.message}")
        } finally {
            runCatching { session?.stopRepeating() }
            runCatching { session?.close() }
            runCatching { device?.close() }
            runCatching { rawReader.close() }
            runCatching { yuvReader.close() }
            thread.quitSafely()
        }
    }

    private sealed interface PtcRunOutcome {
        data class Success(val profile: SavedPtcProfile, val framesUsed: Int) : PtcRunOutcome
        data class Rejected(val reason: String, val rho1: Double?) : PtcRunOutcome
        data class Failed(val reason: String) : PtcRunOutcome
    }

    private fun runPtcCharacterization(
        driver: SessionDriver,
        grabber: RawFrameGrabber,
        profile: RawHardwareProfile,
        previewSeedExposureNanos: Long?,
        previewSeedIso: Int?,
    ): PtcRunOutcome {
        val calIso = QuantumRadiometry.selectPtcIso(profile.minIso, profile.maxAnalogIso)
        val maxPtcExp = min(profile.maxExposureNanos, QuantumRadiometry.PTC_MAX_EXPOSURE_NANOS)
        var framesUsed = 0

        // 1. Dark pair at minimum exposure for read-noise cross-check.
        val darkApplied = driver.hold(calIso, profile.minExposureNanos, requiredResults = 2)
            ?: return PtcRunOutcome.Failed("PTC dark frame CaptureResult missing")
        val darkPair = grabber.capturePatchPair(timeoutMillis = 2_500L)
            ?: return PtcRunOutcome.Failed("PTC dark RAW pair timeout")
        framesUsed += 2
        val darkBlacks = darkApplied.dynamicBlackLevels ?: profile.staticBlackLevels
        val darkStats = RawFrameAnalyzer.analysePatchPair(
            darkPair.first,
            darkPair.second,
            PATCH_SIZE,
            profile.whiteLevel,
            darkBlacks,
            profile.cfa,
        )

        // 2. Auto-range pt1 into [0.05, 0.30] of full scale so 2x pt2 stays unsaturated (< 0.60).
        var expNanos = if (previewSeedExposureNanos != null && previewSeedIso != null && previewSeedIso > 0) {
            (previewSeedExposureNanos.toDouble() * previewSeedIso.toDouble() / calIso.toDouble())
                .toLong()
                .coerceIn(profile.minExposureNanos, maxPtcExp)
        } else {
            30_000_000L.coerceIn(profile.minExposureNanos, maxPtcExp)
        }

        var pt1Stats: PatchPairStats? = null
        var pt1Applied = darkApplied
        for (attempt in 1..4) {
            val applied = driver.hold(calIso, expNanos, requiredResults = 2)
                ?: return PtcRunOutcome.Failed("PTC pt1 CaptureResult missing")
            val pair = grabber.capturePatchPair(
                timeoutMillis = max(3_000L, applied.exposureNanos / 1_000_000L * 4 + 1_500L),
            ) ?: return PtcRunOutcome.Failed("PTC pt1 RAW pair timeout")
            framesUsed += 2
            val blacks = applied.dynamicBlackLevels ?: profile.staticBlackLevels
            val stats = RawFrameAnalyzer.analysePatchPair(
                pair.first,
                pair.second,
                PATCH_SIZE,
                profile.whiteLevel,
                blacks,
                profile.cfa,
            )
            pt1Stats = stats
            pt1Applied = applied
            if (stats.normalizedSignal in 0.04..0.32 && stats.saturatedFraction < 0.01) {
                break
            }
            val scale = when {
                !stats.normalizedSignal.isFinite() || stats.normalizedSignal <= 0.002 -> 8.0
                stats.normalizedSignal > 0.32 -> (0.14 / stats.normalizedSignal).coerceIn(0.125, 0.5)
                else -> (0.14 / stats.normalizedSignal).coerceIn(2.0, 12.0)
            }
            val next = (applied.exposureNanos * scale).toLong().coerceIn(profile.minExposureNanos, maxPtcExp)
            if (abs(next - applied.exposureNanos) <= applied.exposureNanos / 20) break
            expNanos = next
        }

        val s1 = pt1Stats ?: return PtcRunOutcome.Failed("PTC pt1 unavailable")
        if (!s1.meanSignal.isFinite() || s1.meanSignal < 5.0) {
            return PtcRunOutcome.Rejected("scene too dark for PTC self-check (mu=${s1.meanSignal})", s1.lag1Corr)
        }

        // 3. Second exposure at 2x (or 0.5x if near ceiling) for slope g = dV / dmu.
        val t2Nanos = if (pt1Applied.exposureNanos * 2 <= maxPtcExp && s1.normalizedSignal < 0.26) {
            pt1Applied.exposureNanos * 2
        } else {
            (pt1Applied.exposureNanos / 2).coerceAtLeast(profile.minExposureNanos)
        }
        val pt2Applied = driver.hold(calIso, t2Nanos, requiredResults = 2)
            ?: return PtcRunOutcome.Failed("PTC pt2 CaptureResult missing")
        val pair2 = grabber.capturePatchPair(
            timeoutMillis = max(3_000L, pt2Applied.exposureNanos / 1_000_000L * 4 + 1_500L),
        ) ?: return PtcRunOutcome.Failed("PTC pt2 RAW pair timeout")
        framesUsed += 2
        val blacks2 = pt2Applied.dynamicBlackLevels ?: profile.staticBlackLevels
        val s2 = RawFrameAnalyzer.analysePatchPair(
            pair2.first,
            pair2.second,
            PATCH_SIZE,
            profile.whiteLevel,
            blacks2,
            profile.cfa,
        )

        val p1 = QuantumRadiometry.PtcPoint(
            exposureNanos = pt1Applied.exposureNanos,
            meanSignalDn = s1.meanSignal,
            normalizedSignal = s1.normalizedSignal,
            fullRangeDn = s1.fullRange,
            varianceDn2 = s1.variance,
            lag1Corr = s1.lag1Corr,
            saturatedFraction = s1.saturatedFraction,
        )
        val p2 = QuantumRadiometry.PtcPoint(
            exposureNanos = pt2Applied.exposureNanos,
            meanSignalDn = s2.meanSignal,
            normalizedSignal = s2.normalizedSignal,
            fullRangeDn = s2.fullRange,
            varianceDn2 = s2.variance,
            lag1Corr = s2.lag1Corr,
            saturatedFraction = s2.saturatedFraction,
        )

        return when (
            val result = QuantumRadiometry.characterizeFromTwoPoints(
                pt1 = p1,
                pt2 = p2,
                calIso = pt2Applied.iso,
                minIso = profile.minIso,
                pixelAreaUm2 = profile.pixelAreaUm2,
                darkVarianceDn2 = darkStats.variance,
            )
        ) {
            is QuantumRadiometry.PtcCharacterizationResult.Success -> PtcRunOutcome.Success(
                profile = SavedPtcProfile(
                    cameraId = profile.cameraId,
                    gainPerIso = result.gainPerIso,
                    calIso = result.calIso,
                    fullWellAtMinIso = result.fullWellAtMinIso,
                    trueBaseIsoSat = result.trueBaseIsoSat,
                    rho1 = result.rho1,
                    pixelAreaUm2 = profile.pixelAreaUm2,
                ),
                framesUsed = framesUsed,
            )
            is QuantumRadiometry.PtcCharacterizationResult.Rejected ->
                PtcRunOutcome.Rejected(result.reason, result.rho1)
        }
    }

    @SuppressLint("MissingPermission")
    private fun openCameraWithRetry(
        manager: CameraManager,
        cameraId: String,
        handler: Handler,
    ): CameraDevice {
        var lastError: Throwable? = null
        repeat(3) { attempt ->
            try {
                val latch = CountDownLatch(1)
                var opened: CameraDevice? = null
                var error: Throwable? = null
                manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        opened = camera
                        latch.countDown()
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        error = IllegalStateException("camera disconnected")
                        latch.countDown()
                    }

                    override fun onError(camera: CameraDevice, code: Int) {
                        camera.close()
                        error = IllegalStateException("camera error $code")
                        latch.countDown()
                    }
                }, handler)
                if (!latch.await(5, TimeUnit.SECONDS)) {
                    throw IllegalStateException("timed out opening camera")
                }
                error?.let { throw it }
                return checkNotNull(opened)
            } catch (t: Throwable) {
                lastError = t
                if (attempt < 2) Thread.sleep(150L)
            }
        }
        throw lastError ?: IllegalStateException("failed to open camera")
    }

    @Suppress("DEPRECATION")
    private fun createSession(
        device: CameraDevice,
        surfaces: List<Surface>,
        handler: Handler,
    ): CameraCaptureSession {
        val latch = CountDownLatch(1)
        var session: CameraCaptureSession? = null
        var error: Throwable? = null
        device.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) {
                session = s
                latch.countDown()
            }

            override fun onConfigureFailed(s: CameraCaptureSession) {
                error = IllegalStateException("RAW session configure failed")
                latch.countDown()
            }
        }, handler)
        if (!latch.await(5, TimeUnit.SECONDS)) {
            throw IllegalStateException("timed out configuring RAW session")
        }
        error?.let { throw it }
        return checkNotNull(session)
    }

    private data class AppliedCapture(
        val aperture: Double,
        val exposureNanos: Long,
        val iso: Int,
        val aeMode: Int?,
        val dynamicBlackLevels: DoubleArray?,
    )

    private class SessionDriver(
        private val device: CameraDevice,
        private val session: CameraCaptureSession,
        private val handler: Handler,
        private val profile: RawHardwareProfile,
        private val surfaces: List<Surface>,
    ) {
        fun hold(iso: Int, exposureNanos: Long, requiredResults: Int): AppliedCapture? {
            val clampedExp = exposureNanos.coerceIn(profile.minExposureNanos, profile.maxExposureNanos)
            val clampedIso = iso.coerceIn(profile.minIso, profile.maxIso)
            val frameDuration = max(clampedExp, MIN_FRAME_DURATION_NANOS)
            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                surfaces.forEach { addTarget(it) }
                set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                set(CaptureRequest.SENSOR_SENSITIVITY, clampedIso)
                set(CaptureRequest.SENSOR_EXPOSURE_TIME, clampedExp)
                set(CaptureRequest.SENSOR_FRAME_DURATION, frameDuration)
                set(CaptureRequest.CONTROL_CAPTURE_INTENT, CameraMetadata.CONTROL_CAPTURE_INTENT_PREVIEW)
                set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_OFF)
                set(CaptureRequest.HOT_PIXEL_MODE, CameraMetadata.HOT_PIXEL_MODE_OFF)
                set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && profile.supportsPostRawBoost) {
                    set(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST, 100)
                }
                if (profile.supportsAwbLock) {
                    set(CaptureRequest.CONTROL_AWB_LOCK, true)
                }
            }

            val latch = CountDownLatch(requiredResults)
            var latest: AppliedCapture? = null
            var seen = 0
            session.setRepeatingRequest(
                builder.build(),
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        s: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult,
                    ) {
                        val t = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return
                        val appliedIso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: return
                        val ap = result.get(CaptureResult.LENS_APERTURE)?.toDouble() ?: profile.aperture
                        val ae = result.get(CaptureResult.CONTROL_AE_MODE)
                        val dynBlacks = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                            result.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)
                                ?.takeIf { it.size >= 4 && it.all(Float::isFinite) }
                                ?.let { doubleArrayOf(it[0].toDouble(), it[1].toDouble(), it[2].toDouble(), it[3].toDouble()) }
                        } else {
                            null
                        }
                        latest = AppliedCapture(ap, t, appliedIso, ae, dynBlacks)
                        seen += 1
                        if (seen <= requiredResults) latch.countDown()
                    }
                },
                handler,
            )

            val timeoutMs = max(3_000L, clampedExp / 1_000_000L * (requiredResults + 1) + 2_000L)
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            Thread.sleep(SETTLE_SLEEP_MS)
            return latest
        }
    }

    private class RawFrameGrabber(private val patchSize: Int) {
        private enum class GrabMode { IDLE, PATCH_PAIR, ROI_SINGLE }

        private val lock = Any()
        private var mode = GrabMode.IDLE
        private var skipFirst = true
        private var firstPatch: IntArray? = null
        private var secondPatch: IntArray? = null
        private var roiTarget: SensorRect? = null
        private var roiWhiteLevel: Double = 1023.0
        private var roiBlacks: DoubleArray = DoubleArray(4) { 0.0 }
        private var roiCfa: Int = RawFrameAnalyzer.CFA_RGGB
        private var roiResult: RawRegionStats? = null
        private var latch: CountDownLatch? = null

        fun capturePatchPair(timeoutMillis: Long): Pair<IntArray, IntArray>? {
            val l = CountDownLatch(1)
            synchronized(lock) {
                mode = GrabMode.PATCH_PAIR
                skipFirst = true
                firstPatch = null
                secondPatch = null
                latch = l
            }
            val ok = l.await(timeoutMillis, TimeUnit.MILLISECONDS)
            synchronized(lock) {
                mode = GrabMode.IDLE
                val a = firstPatch
                val b = secondPatch
                return if (ok && a != null && b != null) a to b else null
            }
        }

        fun captureRoiStats(
            roi: SensorRect,
            whiteLevel: Double,
            blackLevels: DoubleArray,
            cfa: Int,
            timeoutMillis: Long,
        ): RawRegionStats? {
            val l = CountDownLatch(1)
            synchronized(lock) {
                mode = GrabMode.ROI_SINGLE
                skipFirst = true
                roiTarget = roi
                roiWhiteLevel = whiteLevel
                roiBlacks = blackLevels
                roiCfa = cfa
                roiResult = null
                latch = l
            }
            val ok = l.await(timeoutMillis, TimeUnit.MILLISECONDS)
            synchronized(lock) {
                mode = GrabMode.IDLE
                return if (ok) roiResult else null
            }
        }

        fun consume(reader: ImageReader) {
            val image: Image = reader.acquireLatestImage() ?: return
            try {
                val activeMode = synchronized(lock) {
                    if (mode == GrabMode.IDLE) {
                        GrabMode.IDLE
                    } else if (skipFirst) {
                        skipFirst = false
                        GrabMode.IDLE
                    } else {
                        mode
                    }
                }
                when (activeMode) {
                    GrabMode.IDLE -> Unit
                    GrabMode.PATCH_PAIR -> {
                        val patch = RawFrameAnalyzer.copyCenterPatch(image, patchSize)
                        synchronized(lock) {
                            if (mode != GrabMode.PATCH_PAIR) return
                            if (firstPatch == null) {
                                firstPatch = patch
                            } else if (secondPatch == null) {
                                secondPatch = patch
                                mode = GrabMode.IDLE
                                latch?.countDown()
                            }
                        }
                    }
                    GrabMode.ROI_SINGLE -> {
                        val roi = synchronized(lock) { roiTarget } ?: return
                        val white = synchronized(lock) { roiWhiteLevel }
                        val blacks = synchronized(lock) { roiBlacks }
                        val cfa = synchronized(lock) { roiCfa }
                        val stats = RawFrameAnalyzer.analyzeRawImage(image, roi, white, blacks, cfa)
                        synchronized(lock) {
                            if (mode != GrabMode.ROI_SINGLE) return
                            roiResult = stats
                            mode = GrabMode.IDLE
                            latch?.countDown()
                        }
                    }
                }
            } finally {
                image.close()
            }
        }
    }
}
