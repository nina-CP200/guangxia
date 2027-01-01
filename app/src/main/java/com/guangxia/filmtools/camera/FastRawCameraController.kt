package com.guangxia.filmtools.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.TextureView
import com.guangxia.filmtools.core.MeteringMode
import com.guangxia.filmtools.core.QuantumRadiometry
import com.guangxia.filmtools.core.ReadingStatus
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal data class PreviewTransformSpec(
    val scaleX: Float,
    val scaleY: Float,
    val rotationDegrees: Float,
)

/**
 * Computes FILL_CENTER transform parameters for a Camera2-backed [TextureView] so the viewfinder
 * matches [RawFrameAnalyzer.displayPointToSensorRect] with 1:1 square pixels and zero distortion.
 */
internal fun computePreviewFillCenterTransform(
    viewWidth: Int,
    viewHeight: Int,
    bufferWidth: Int,
    bufferHeight: Int,
    sensorOrientation: Int,
    displayRotationDegrees: Int,
): PreviewTransformSpec {
    if (viewWidth <= 0 || viewHeight <= 0 || bufferWidth <= 0 || bufferHeight <= 0) {
        return PreviewTransformSpec(1f, 1f, 0f)
    }
    val rot = ((displayRotationDegrees % 360) + 360) % 360
    val relSensorRot = ((sensorOrientation - rot) % 360 + 360) % 360
    val swapped = relSensorRot == 90 || relSensorRot == 270
    val uprightW = if (swapped) bufferHeight.toDouble() else bufferWidth.toDouble()
    val uprightH = if (swapped) bufferWidth.toDouble() else bufferHeight.toDouble()
    val uprightAspect = uprightW / uprightH
    val viewAspect = viewWidth.toDouble() / viewHeight.toDouble()

    val (baseScaleX, baseScaleY) = if (viewAspect > uprightAspect) {
        1.0 to (viewAspect / uprightAspect)
    } else {
        (uprightAspect / viewAspect) to 1.0
    }

    // TextureView applies the natural-orientation (ROTATION_0) camera transform automatically.
    // For landscape display rotations (90/270), compensate the additional display rotation.
    return when (rot) {
        90 -> PreviewTransformSpec(
            scaleX = (baseScaleY * viewHeight / viewWidth).toFloat(),
            scaleY = (baseScaleX * viewWidth / viewHeight).toFloat(),
            rotationDegrees = -90f,
        )
        270 -> PreviewTransformSpec(
            scaleX = (baseScaleY * viewHeight / viewWidth).toFloat(),
            scaleY = (baseScaleX * viewWidth / viewHeight).toFloat(),
            rotationDegrees = 90f,
        )
        180 -> PreviewTransformSpec(
            scaleX = baseScaleX.toFloat(),
            scaleY = baseScaleY.toFloat(),
            rotationDegrees = 180f,
        )
        else -> PreviewTransformSpec(
            scaleX = baseScaleX.toFloat(),
            scaleY = baseScaleY.toFloat(),
            rotationDegrees = 0f,
        )
    }
}

/** Verifies a [TotalCaptureResult] actually reflects our manual AE_MODE_OFF request. */
internal fun manualSettingsMatch(
    appliedAeMode: Int?,
    appliedIso: Int,
    appliedExpNanos: Long,
    targetIso: Int,
    targetExpNanos: Long,
): Boolean {
    if (appliedAeMode != CameraMetadata.CONTROL_AE_MODE_OFF) return false
    val isoTol = max(4, targetIso / 15)
    if (abs(appliedIso - targetIso) > isoTol) return false
    val expTol = max(1_000_000L, targetExpNanos / 8)
    if (abs(appliedExpNanos - targetExpNanos) > expTol) return false
    return true
}

internal data class MatchedFrame<R, D>(
    val timestampNanos: Long,
    val result: R,
    val data: D,
)

/**
 * Pairs Camera2 `TotalCaptureResult` metadata with extracted `RAW_SENSOR` image payloads by exact
 * `SENSOR_TIMESTAMP`, ignoring the first [settleCount] matching frames to absorb any 1-frame HAL
 * pipeline latency without fixed sleeps.
 */
internal class TimestampFrameMatcher<R, D>(
    private val settleCount: Int,
    private val requiredPairs: Int,
) {
    private val lock = Any()
    private var matchedResultCount = 0
    private val acceptedResults = LinkedHashMap<Long, R>()
    private val pendingData = LinkedHashMap<Long, D>()
    private val completed = ArrayList<MatchedFrame<R, D>>(requiredPairs)
    private val latch = CountDownLatch(1)
    private var closed = false

    fun onMatchingResult(timestampNanos: Long, result: R) {
        synchronized(lock) {
            if (closed || completed.size >= requiredPairs) return
            matchedResultCount += 1
            if (matchedResultCount <= settleCount) return
            val existingData = pendingData.remove(timestampNanos)
            if (existingData != null) {
                completed.add(MatchedFrame(timestampNanos, result, existingData))
                if (completed.size >= requiredPairs) {
                    closed = true
                    latch.countDown()
                }
            } else {
                acceptedResults[timestampNanos] = result
                trimOldest(acceptedResults, 6)
            }
        }
    }

    fun onImageData(timestampNanos: Long, data: D) {
        synchronized(lock) {
            if (closed || completed.size >= requiredPairs) return
            val existingResult = acceptedResults.remove(timestampNanos)
            if (existingResult != null) {
                completed.add(MatchedFrame(timestampNanos, existingResult, data))
                if (completed.size >= requiredPairs) {
                    closed = true
                    latch.countDown()
                }
            } else {
                pendingData[timestampNanos] = data
                trimOldest(pendingData, 6)
            }
        }
    }

    fun cancel() {
        synchronized(lock) {
            closed = true
            latch.countDown()
        }
    }

    fun await(timeoutMillis: Long): List<MatchedFrame<R, D>>? {
        val ok = latch.await(timeoutMillis, TimeUnit.MILLISECONDS)
        synchronized(lock) {
            closed = true
            return if (ok && completed.size >= requiredPairs) completed.toList() else null
        }
    }

    private fun <V> trimOldest(map: LinkedHashMap<Long, V>, maxSize: Int) {
        while (map.size > maxSize) {
            val firstKey = map.keys.firstOrNull() ?: break
            map.remove(firstKey)
        }
    }
}

/**
 * Persistent Camera2 `TextureView` + `RAW_SENSOR` controller for near-instant (~70–150ms)
 * ISO-free quantum shot-noise metering with zero camera close/reopen and zero preview blackout.
 */
internal class FastRawCameraController(
    private val context: Context,
    private val textureView: TextureView,
    private val profile: RawHardwareProfile,
    private val onQuantumReading: (QuantumRawMeasurement) -> Unit,
    private val onMeasuringChange: (Boolean, String?) -> Unit,
    private val onError: (String) -> Unit,
    private val onFallbackToCompat: (String) -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val sessionLock = Any()

    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var measureExecutor: ExecutorService? = null

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private var rawReader: ImageReader? = null

    @Volatile private var started = false
    @Volatile private var resumed = false
    @Volatile private var opening = false
    @Volatile private var measuring = false
    @Volatile private var mode: MeteringMode = MeteringMode.AVERAGE
    @Volatile private var exposurePointX = 0.5f
    @Volatile private var exposurePointY = 0.5f
    @Volatile private var exposureLocked = false
    @Volatile private var savedPtcProfile: SavedPtcProfile? = null
    @Volatile private var latestPreviewExposureNanos: Long? = null
    @Volatile private var latestPreviewIso: Int? = null
    @Volatile private var cachedViewWidth = 0
    @Volatile private var cachedViewHeight = 0
    @Volatile private var cachedDisplayRotation = 0
    @Volatile private var measurementSeq = 0L

    private var activeManualJob: ManualCaptureJob? = null

    private data class AppliedMeta(
        val aperture: Double,
        val exposureNanos: Long,
        val iso: Int,
        val aeMode: Int?,
        val dynamicBlackLevels: DoubleArray?,
    )

    private sealed interface ManualCaptureJob {
        val targetIso: Int
        val targetExpNanos: Long

        fun onCaptureResult(timestampNanos: Long, meta: AppliedMeta)
        fun onRawImage(timestampNanos: Long, image: android.media.Image)
        fun cancel()

        class RoiJob(
            override val targetIso: Int,
            override val targetExpNanos: Long,
            private val roi: SensorRect,
            private val whiteLevel: Double,
            private val staticBlacks: DoubleArray,
            private val cfa: Int,
        ) : ManualCaptureJob {
            val matcher = TimestampFrameMatcher<AppliedMeta, RawRegionStats>(
                settleCount = 1,
                requiredPairs = 1,
            )

            override fun onCaptureResult(timestampNanos: Long, meta: AppliedMeta) {
                if (manualSettingsMatch(meta.aeMode, meta.iso, meta.exposureNanos, targetIso, targetExpNanos)) {
                    matcher.onMatchingResult(timestampNanos, meta)
                }
            }

            override fun onRawImage(timestampNanos: Long, image: android.media.Image) {
                val stats = RawFrameAnalyzer.analyzeRawImage(image, roi, whiteLevel, staticBlacks, cfa)
                matcher.onImageData(timestampNanos, stats)
            }

            override fun cancel() = matcher.cancel()
        }

        class PatchPairJob(
            override val targetIso: Int,
            override val targetExpNanos: Long,
            private val patchSize: Int,
        ) : ManualCaptureJob {
            val matcher = TimestampFrameMatcher<AppliedMeta, IntArray>(
                settleCount = 1,
                requiredPairs = 2,
            )

            override fun onCaptureResult(timestampNanos: Long, meta: AppliedMeta) {
                if (manualSettingsMatch(meta.aeMode, meta.iso, meta.exposureNanos, targetIso, targetExpNanos)) {
                    matcher.onMatchingResult(timestampNanos, meta)
                }
            }

            override fun onRawImage(timestampNanos: Long, image: android.media.Image) {
                val patch = RawFrameAnalyzer.copyCenterPatch(image, patchSize)
                matcher.onImageData(timestampNanos, patch)
            }

            override fun cancel() = matcher.cancel()
        }
    }

    private val surfaceListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
            configureTextureTransform(width, height)
            if (started && resumed) openCameraIfReady()
        }

        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
            configureTextureTransform(width, height)
        }

        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
            closeCameraResources()
            return true
        }

        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
    }

    fun start(initialMode: MeteringMode) {
        started = true
        mode = initialMode
        ensureBackgroundThreads()
        textureView.surfaceTextureListener = surfaceListener
        if (textureView.isAvailable) {
            configureTextureTransform(textureView.width, textureView.height)
            if (resumed) openCameraIfReady()
        }
    }

    fun onResume() {
        resumed = true
        ensureBackgroundThreads()
        if (started && textureView.isAvailable) {
            configureTextureTransform(textureView.width, textureView.height)
            openCameraIfReady()
        }
    }

    fun onPause() {
        resumed = false
        closeCameraResources()
    }

    fun stop() {
        started = false
        resumed = false
        closeCameraResources()
        measureExecutor?.shutdownNow()
        measureExecutor = null
        cameraThread?.quitSafely()
        cameraThread = null
        cameraHandler = null
    }

    fun updateSavedPtcProfile(ptc: SavedPtcProfile?) {
        savedPtcProfile = ptc
    }

    fun setMode(newMode: MeteringMode) {
        if (mode == newMode) return
        mode = newMode
        if (!measuring) applyPreviewRepeatingAsync()
    }

    fun setExposurePoint(x: Float, y: Float) {
        exposurePointX = x.coerceIn(0f, 1f)
        exposurePointY = y.coerceIn(0f, 1f)
        if (mode == MeteringMode.CENTER && !measuring) applyPreviewRepeatingAsync()
    }

    fun setExposureLocked(locked: Boolean) {
        if (exposureLocked == locked) return
        exposureLocked = locked
        if (!measuring) applyPreviewRepeatingAsync()
    }

    fun requestMeasurement(forceRecalibratePtc: Boolean = false) {
        if (measuring) return
        val session = synchronized(sessionLock) { captureSession }
        val device = synchronized(sessionLock) { cameraDevice }
        if (session == null || device == null) {
            onError("相机尚未就绪，请稍后再试")
            return
        }

        measuring = true
        val id = ++measurementSeq
        val currentPtc = savedPtcProfile?.takeIf { it.isValidFor(profile.cameraId) && !forceRecalibratePtc }
        val statusText = if (currentPtc == null) "正在物理自测传感器…" else "RAW 测光中…"
        onMeasuringChange(true, statusText)

        val snapMode = mode
        val snapX = exposurePointX
        val snapY = exposurePointY
        val snapViewW = textureView.width
        val snapViewH = textureView.height
        val snapDisplayRot = displayRotationDegrees()
        val seedExp = latestPreviewExposureNanos
        val seedIso = latestPreviewIso

        ensureBackgroundThreads()
        measureExecutor?.execute {
            val outcome = runFastMeasurement(
                savedPtc = currentPtc,
                forceRecalibratePtc = forceRecalibratePtc,
                snapMode = snapMode,
                snapX = snapX,
                snapY = snapY,
                snapViewW = snapViewW,
                snapViewH = snapViewH,
                snapDisplayRot = snapDisplayRot,
                seedExpNanos = seedExp,
                seedIso = seedIso,
            )
            // Always restore normal live AE preview on the persistent session immediately.
            applyPreviewRepeatingAsync()

            mainHandler.post {
                measuring = false
                onMeasuringChange(false, null)
                when (outcome) {
                    is RawMeasureOutcome.Measured -> {
                        outcome.reading.newPtcProfile?.let { newPtc ->
                            savedPtcProfile = newPtc
                            MeterLogStore.append(
                                context,
                                String.format(
                                    Locale.US,
                                    "PTC_CAL id=%d cam=%s calIso=%d gPerIso=%.6f fullWell=%.0f trueBaseIso=%.2f rho1=%.4f area=%.3fum2 fast=1",
                                    id,
                                    newPtc.cameraId,
                                    newPtc.calIso,
                                    newPtc.gainPerIso,
                                    newPtc.fullWellAtMinIso,
                                    newPtc.trueBaseIsoSat,
                                    newPtc.rho1,
                                    newPtc.pixelAreaUm2,
                                ),
                            )
                        }
                        onQuantumReading(outcome.reading)
                    }
                    is RawMeasureOutcome.PtcRejected -> {
                        MeterLogStore.append(
                            context,
                            "PTC_REJECT id=$id cam=${profile.cameraId} rho1=${outcome.rho1} reason=${outcome.reason}; fallback=compat",
                        )
                        onError("传感器 RAW 自检未通过（${outcome.reason}），已切换兼容测光")
                        onFallbackToCompat(outcome.reason)
                    }
                    is RawMeasureOutcome.Failed -> {
                        MeterLogStore.append(
                            context,
                            "FAST_RAW_FAIL id=$id cam=${profile.cameraId} reason=${outcome.reason}",
                        )
                        onError("RAW 测光失败（${outcome.reason}），请重试")
                    }
                }
            }
        }
    }

    private fun runFastMeasurement(
        savedPtc: SavedPtcProfile?,
        forceRecalibratePtc: Boolean,
        snapMode: MeteringMode,
        snapX: Float,
        snapY: Float,
        snapViewW: Int,
        snapViewH: Int,
        snapDisplayRot: Int,
        seedExpNanos: Long?,
        seedIso: Int?,
    ): RawMeasureOutcome {
        val startNanos = SystemClock.elapsedRealtimeNanos()
        var activePtc = savedPtc?.takeIf { it.isValidFor(profile.cameraId) && !forceRecalibratePtc }
        var newlyComputedPtc: SavedPtcProfile? = null
        var totalFrames = 0

        try {
            if (activePtc == null) {
                when (val ptcOutcome = runFastPtc(seedExpNanos, seedIso)) {
                    is FastPtcOutcome.Success -> {
                        activePtc = ptcOutcome.profile
                        newlyComputedPtc = ptcOutcome.profile
                        totalFrames += ptcOutcome.framesUsed
                    }
                    is FastPtcOutcome.Rejected -> return RawMeasureOutcome.PtcRejected(ptcOutcome.reason, ptcOutcome.rho1)
                    is FastPtcOutcome.Failed -> return RawMeasureOutcome.Failed(ptcOutcome.reason)
                }
            }

            val rotationDegrees = (profile.sensorOrientation - snapDisplayRot + 360) % 360
            val roi = RawFrameAnalyzer.displayPointToSensorRect(
                pointX = snapX,
                pointY = snapY,
                viewWidth = snapViewW,
                viewHeight = snapViewH,
                sensorWidth = profile.rawSize.width,
                sensorHeight = profile.rawSize.height,
                rotationDegrees = rotationDegrees,
                mode = snapMode,
            )

            val highAnalogIso = QuantumRadiometry.selectPtcIso(profile.minIso, profile.maxAnalogIso)
            val maxDailyExp = min(profile.maxExposureNanos, QuantumRadiometry.DAILY_MAX_EXPOSURE_NANOS)
            val initial = QuantumRadiometry.selectDailyOperatingPoint(
                previewExposureNanos = seedExpNanos,
                previewIso = seedIso,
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
                val frame = captureMatchedRoi(currentIso, currentExpNanos, roi)
                    ?: return RawMeasureOutcome.Failed("RAW frame timeout")
                totalFrames += 1

                val applied = frame.result
                val stats = applyDynamicBlackOffset(frame.data, applied.dynamicBlackLevels)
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
                            return RawMeasureOutcome.Failed("non-finite EV")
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
                            currentExpNanos = 80_000_000L.coerceIn(profile.minExposureNanos, maxDailyExp)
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
            return RawMeasureOutcome.Failed("RAW auto-range did not settle")
        } catch (t: Throwable) {
            Log.w(TAG, "FastRawCameraController measure failed: ${t.javaClass.simpleName}: ${t.message}")
            return RawMeasureOutcome.Failed("${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private sealed interface FastPtcOutcome {
        data class Success(val profile: SavedPtcProfile, val framesUsed: Int) : FastPtcOutcome
        data class Rejected(val reason: String, val rho1: Double?) : FastPtcOutcome
        data class Failed(val reason: String) : FastPtcOutcome
    }

    private fun runFastPtc(seedExpNanos: Long?, seedIso: Int?): FastPtcOutcome {
        val calIso = QuantumRadiometry.selectPtcIso(profile.minIso, profile.maxAnalogIso)
        val maxPtcExp = min(profile.maxExposureNanos, QuantumRadiometry.PTC_MAX_EXPOSURE_NANOS)
        var framesUsed = 0

        val darkPair = captureMatchedPatchPair(calIso, profile.minExposureNanos)
            ?: return FastPtcOutcome.Failed("PTC dark RAW timeout")
        framesUsed += 2
        val darkBlacks = darkPair.second.result.dynamicBlackLevels ?: profile.staticBlackLevels
        val darkStats = RawFrameAnalyzer.analysePatchPair(
            darkPair.first.data,
            darkPair.second.data,
            PATCH_SIZE,
            profile.whiteLevel,
            darkBlacks,
            profile.cfa,
        )

        var expNanos = if (seedExpNanos != null && seedIso != null && seedIso > 0) {
            (seedExpNanos.toDouble() * seedIso.toDouble() / calIso.toDouble())
                .toLong()
                .coerceIn(profile.minExposureNanos, maxPtcExp)
        } else {
            25_000_000L.coerceIn(profile.minExposureNanos, maxPtcExp)
        }

        var pt1Stats: PatchPairStats? = null
        var pt1Applied = darkPair.second.result
        for (attempt in 1..4) {
            val pair = captureMatchedPatchPair(calIso, expNanos)
                ?: return FastPtcOutcome.Failed("PTC pt1 RAW timeout")
            framesUsed += 2
            val applied = pair.second.result
            val blacks = applied.dynamicBlackLevels ?: profile.staticBlackLevels
            val stats = RawFrameAnalyzer.analysePatchPair(
                pair.first.data,
                pair.second.data,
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

        val s1 = pt1Stats ?: return FastPtcOutcome.Failed("PTC pt1 unavailable")
        if (!s1.meanSignal.isFinite() || s1.meanSignal < 5.0) {
            return FastPtcOutcome.Rejected("scene too dark for PTC (mu=${s1.meanSignal})", s1.lag1Corr)
        }

        val t2Nanos = if (pt1Applied.exposureNanos * 2 <= maxPtcExp && s1.normalizedSignal < 0.26) {
            pt1Applied.exposureNanos * 2
        } else {
            (pt1Applied.exposureNanos / 2).coerceAtLeast(profile.minExposureNanos)
        }
        val pair2 = captureMatchedPatchPair(calIso, t2Nanos)
            ?: return FastPtcOutcome.Failed("PTC pt2 RAW timeout")
        framesUsed += 2
        val pt2Applied = pair2.second.result
        val blacks2 = pt2Applied.dynamicBlackLevels ?: profile.staticBlackLevels
        val s2 = RawFrameAnalyzer.analysePatchPair(
            pair2.first.data,
            pair2.second.data,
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
            is QuantumRadiometry.PtcCharacterizationResult.Success -> FastPtcOutcome.Success(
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
                FastPtcOutcome.Rejected(result.reason, result.rho1)
        }
    }

    private fun captureMatchedRoi(
        iso: Int,
        exposureNanos: Long,
        roi: SensorRect,
    ): MatchedFrame<AppliedMeta, RawRegionStats>? {
        val clampedIso = iso.coerceIn(profile.minIso, profile.maxIso)
        val clampedExp = exposureNanos.coerceIn(profile.minExposureNanos, profile.maxExposureNanos)
        val job = ManualCaptureJob.RoiJob(
            targetIso = clampedIso,
            targetExpNanos = clampedExp,
            roi = roi,
            whiteLevel = profile.whiteLevel,
            staticBlacks = profile.staticBlackLevels,
            cfa = profile.cfa,
        )
        if (!startManualRepeating(clampedIso, clampedExp, job)) return null
        val timeoutMs = max(2_000L, clampedExp / 1_000_000L * 5 + 1_200L)
        val results = job.matcher.await(timeoutMs)
        synchronized(sessionLock) {
            if (activeManualJob === job) activeManualJob = null
        }
        return results?.firstOrNull()
    }

    private fun captureMatchedPatchPair(
        iso: Int,
        exposureNanos: Long,
    ): Pair<MatchedFrame<AppliedMeta, IntArray>, MatchedFrame<AppliedMeta, IntArray>>? {
        val clampedIso = iso.coerceIn(profile.minIso, profile.maxIso)
        val clampedExp = exposureNanos.coerceIn(profile.minExposureNanos, profile.maxExposureNanos)
        val job = ManualCaptureJob.PatchPairJob(
            targetIso = clampedIso,
            targetExpNanos = clampedExp,
            patchSize = PATCH_SIZE,
        )
        if (!startManualRepeating(clampedIso, clampedExp, job)) return null
        val timeoutMs = max(2_500L, clampedExp / 1_000_000L * 6 + 1_500L)
        val results = job.matcher.await(timeoutMs)
        synchronized(sessionLock) {
            if (activeManualJob === job) activeManualJob = null
        }
        return if (results != null && results.size >= 2) results[0] to results[1] else null
    }

    private fun startManualRepeating(
        iso: Int,
        exposureNanos: Long,
        job: ManualCaptureJob,
    ): Boolean {
        val session: CameraCaptureSession
        val device: CameraDevice
        val pSurface: Surface
        val rSurface: Surface
        val handler: Handler
        synchronized(sessionLock) {
            session = captureSession ?: return false
            device = cameraDevice ?: return false
            pSurface = previewSurface ?: return false
            rSurface = rawReader?.surface ?: return false
            handler = cameraHandler ?: return false
            activeManualJob?.cancel()
            activeManualJob = job
        }

        val frameDuration = max(exposureNanos, MIN_FRAME_DURATION_NANOS)
        return runCatching {
            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(pSurface)
                addTarget(rSurface)
                set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                set(CaptureRequest.SENSOR_SENSITIVITY, iso)
                set(CaptureRequest.SENSOR_EXPOSURE_TIME, exposureNanos)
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
            session.setRepeatingRequest(builder.build(), sessionCaptureCallback, handler)
            true
        }.getOrElse { error ->
            Log.w(TAG, "startManualRepeating failed: ${error.message}")
            synchronized(sessionLock) {
                if (activeManualJob === job) activeManualJob = null
            }
            false
        }
    }

    private fun applyDynamicBlackOffset(
        stats: RawRegionStats,
        dynamicBlacks: DoubleArray?,
    ): RawRegionStats {
        if (dynamicBlacks == null || dynamicBlacks.size < 4) return stats
        val (g1Idx, g2Idx) = RawFrameAnalyzer.greenChannelIndices(profile.cfa)
        val staticMean = (profile.staticBlackLevels[g1Idx] + profile.staticBlackLevels[g2Idx]) * 0.5
        val dynMean = (dynamicBlacks[g1Idx] + dynamicBlacks[g2Idx]) * 0.5
        val delta = dynMean - staticMean
        if (!delta.isFinite() || abs(delta) < 1e-4) return stats
        val adjustedSignal = stats.meanGreenSignal - delta
        val adjustedFullRange = (profile.whiteLevel - dynMean).coerceAtLeast(1.0)
        return stats.copy(
            meanGreenSignal = adjustedSignal,
            normalizedSignal = adjustedSignal / adjustedFullRange,
            fullRange = adjustedFullRange,
        )
    }

    private val sessionCaptureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult,
        ) {
            val timestamp = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
            val expNanos = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return
            val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: return
            val aeMode = result.get(CaptureResult.CONTROL_AE_MODE)

            if (aeMode == CameraMetadata.CONTROL_AE_MODE_ON && expNanos > 0L && iso > 0) {
                latestPreviewExposureNanos = expNanos
                latestPreviewIso = iso
                return
            }

            val job = synchronized(sessionLock) { activeManualJob } ?: return
            val ap = result.get(CaptureResult.LENS_APERTURE)?.toDouble() ?: profile.aperture
            val dynBlacks = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                result.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)
                    ?.takeIf { it.size >= 4 && it.all(Float::isFinite) }
                    ?.let { doubleArrayOf(it[0].toDouble(), it[1].toDouble(), it[2].toDouble(), it[3].toDouble()) }
            } else {
                null
            }
            job.onCaptureResult(timestamp, AppliedMeta(ap, expNanos, iso, aeMode, dynBlacks))
        }
    }

    private fun ensureBackgroundThreads() {
        if (cameraThread == null) {
            cameraThread = HandlerThread("GuangXia-FastRawCam").apply { start() }
            cameraHandler = Handler(cameraThread!!.looper)
        }
        if (measureExecutor == null || measureExecutor!!.isShutdown) {
            measureExecutor = Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "GuangXia-FastRawMeasure").apply { isDaemon = true }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun openCameraIfReady() {
        val surfaceTexture = textureView.surfaceTexture ?: return
        val handler: Handler
        synchronized(sessionLock) {
            if (!started || !resumed || opening || cameraDevice != null) return
            opening = true
            handler = cameraHandler ?: run {
                opening = false
                return
            }
        }

        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        handler.post {
            runCatching {
                manager.openCamera(profile.cameraId, object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        val shouldKeep = synchronized(sessionLock) {
                            opening = false
                            if (!started || !resumed) {
                                false
                            } else {
                                cameraDevice = camera
                                true
                            }
                        }
                        if (!shouldKeep) {
                            runCatching { camera.close() }
                            return
                        }
                        createPersistentSession(camera, surfaceTexture, handler)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        synchronized(sessionLock) { opening = false }
                        runCatching { camera.close() }
                        closeCameraResources()
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        synchronized(sessionLock) { opening = false }
                        runCatching { camera.close() }
                        closeCameraResources()
                        mainHandler.post {
                            if (started && resumed) {
                                onFallbackToCompat("camera error $error")
                            }
                        }
                    }
                }, handler)
            }.onFailure { error ->
                synchronized(sessionLock) { opening = false }
                Log.w(TAG, "FastRawCameraController openCamera failed: ${error.message}")
                mainHandler.post {
                    if (started && resumed) {
                        onFallbackToCompat(error.message ?: "无法打开后置摄像头")
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun createPersistentSession(
        device: CameraDevice,
        surfaceTexture: SurfaceTexture,
        handler: Handler,
    ) {
        runCatching {
            surfaceTexture.setDefaultBufferSize(profile.previewSize.width, profile.previewSize.height)
            val pSurface = Surface(surfaceTexture)
            val reader = ImageReader.newInstance(
                profile.rawSize.width,
                profile.rawSize.height,
                ImageFormat.RAW_SENSOR,
                4,
            )
            reader.setOnImageAvailableListener({ r ->
                val image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val job = synchronized(sessionLock) { activeManualJob }
                    if (job != null) {
                        job.onRawImage(image.timestamp, image)
                    }
                } finally {
                    image.close()
                }
            }, handler)

            synchronized(sessionLock) {
                if (!started || !resumed || cameraDevice !== device) {
                    pSurface.release()
                    reader.close()
                    return
                }
                previewSurface = pSurface
                rawReader = reader
            }

            device.createCaptureSession(
                listOf(pSurface, reader.surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        val valid = synchronized(sessionLock) {
                            if (!started || !resumed || cameraDevice !== device) {
                                false
                            } else {
                                captureSession = session
                                true
                            }
                        }
                        if (!valid) {
                            runCatching { session.close() }
                            return
                        }
                        applyPreviewRepeatingLocked(session, device, pSurface, handler)
                        mainHandler.post {
                            if (textureView.isAvailable) {
                                configureTextureTransform(textureView.width, textureView.height)
                            }
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        closeCameraResources()
                        mainHandler.post {
                            if (started && resumed) {
                                onFallbackToCompat("RAW session configure failed")
                            }
                        }
                    }
                },
                handler,
            )
        }.onFailure { error ->
            Log.w(TAG, "createPersistentSession failed: ${error.message}")
            closeCameraResources()
            mainHandler.post {
                if (started && resumed) {
                    onFallbackToCompat(error.message ?: "无法创建测光会话")
                }
            }
        }
    }

    private fun applyPreviewRepeatingAsync() {
        val handler = synchronized(sessionLock) { cameraHandler } ?: return
        handler.post {
            val session: CameraCaptureSession
            val device: CameraDevice
            val pSurface: Surface
            synchronized(sessionLock) {
                session = captureSession ?: return@post
                device = cameraDevice ?: return@post
                pSurface = previewSurface ?: return@post
            }
            applyPreviewRepeatingLocked(session, device, pSurface, handler)
        }
    }

    private fun applyPreviewRepeatingLocked(
        session: CameraCaptureSession,
        device: CameraDevice,
        pSurface: Surface,
        handler: Handler,
    ) {
        runCatching {
            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(pSurface)
                set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
                set(CaptureRequest.CONTROL_CAPTURE_INTENT, CameraMetadata.CONTROL_CAPTURE_INTENT_PREVIEW)
                if (profile.supportsContinuousAf) {
                    set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                }
                if (profile.supportsAeLock) {
                    set(CaptureRequest.CONTROL_AE_LOCK, exposureLocked)
                }
                val active = profile.activeArraySize
                val vW = cachedViewWidth
                val vH = cachedViewHeight
                if (mode == MeteringMode.CENTER && profile.maxAeRegions > 0 && active != null && active.width() > 0 && active.height() > 0 && vW > 0 && vH > 0) {
                    val rot = (profile.sensorOrientation - cachedDisplayRotation + 360) % 360
                    val rect = RawFrameAnalyzer.displayPointToSensorRect(
                        pointX = exposurePointX,
                        pointY = exposurePointY,
                        viewWidth = vW,
                        viewHeight = vH,
                        sensorWidth = active.width(),
                        sensorHeight = active.height(),
                        rotationDegrees = rot,
                        mode = MeteringMode.CENTER,
                    )
                    if (rect.width > 0 && rect.height > 0) {
                        val aeRect = MeteringRectangle(
                            active.left + rect.left,
                            active.top + rect.top,
                            rect.width,
                            rect.height,
                            MeteringRectangle.METERING_WEIGHT_MAX,
                        )
                        set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(aeRect))
                    }
                } else if (profile.maxAeRegions > 0 && active != null) {
                    set(
                        CaptureRequest.CONTROL_AE_REGIONS,
                        arrayOf(MeteringRectangle(active, MeteringRectangle.METERING_WEIGHT_DONT_CARE)),
                    )
                }
            }
            session.setRepeatingRequest(builder.build(), sessionCaptureCallback, handler)
        }.onFailure { error ->
            Log.d(TAG, "applyPreviewRepeating ignored: ${error.message}")
        }
    }

    private fun closeCameraResources() {
        val sessionToClose: CameraCaptureSession?
        val deviceToClose: CameraDevice?
        val surfaceToRelease: Surface?
        val readerToClose: ImageReader?
        synchronized(sessionLock) {
            activeManualJob?.cancel()
            activeManualJob = null
            opening = false
            sessionToClose = captureSession
            captureSession = null
            deviceToClose = cameraDevice
            cameraDevice = null
            surfaceToRelease = previewSurface
            previewSurface = null
            readerToClose = rawReader
            rawReader = null
        }
        runCatching { sessionToClose?.stopRepeating() }
        runCatching { sessionToClose?.close() }
        runCatching { deviceToClose?.close() }
        runCatching { surfaceToRelease?.release() }
        runCatching { readerToClose?.close() }
    }

    private fun configureTextureTransform(viewWidth: Int, viewHeight: Int) {
        if (viewWidth <= 0 || viewHeight <= 0) return
        val displayRot = displayRotationDegrees()
        cachedViewWidth = viewWidth
        cachedViewHeight = viewHeight
        cachedDisplayRotation = displayRot
        val spec = computePreviewFillCenterTransform(
            viewWidth = viewWidth,
            viewHeight = viewHeight,
            bufferWidth = profile.previewSize.width,
            bufferHeight = profile.previewSize.height,
            sensorOrientation = profile.sensorOrientation,
            displayRotationDegrees = displayRot,
        )
        val matrix = Matrix()
        val cx = viewWidth * 0.5f
        val cy = viewHeight * 0.5f
        if (spec.rotationDegrees != 0f) {
            matrix.postRotate(spec.rotationDegrees, cx, cy)
        }
        matrix.postScale(spec.scaleX, spec.scaleY, cx, cy)
        textureView.setTransform(matrix)
    }

    private fun displayRotationDegrees(): Int = when (textureView.display?.rotation) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }

    companion object {
        private const val TAG = "GuangXiaMeter"
        private const val PATCH_SIZE = 256
        private const val MIN_FRAME_DURATION_NANOS = 33_333_333L
    }
}
