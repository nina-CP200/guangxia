package com.guangxia.filmtools.camera

import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SessionConfig
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.guangxia.filmtools.core.MeteringMode
import com.guangxia.filmtools.core.ReadingStatus
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class RawCameraReading(
    val aperture: Double,
    val exposureSeconds: Double,
    val iso: Int,
    val status: ReadingStatus,
    val regionLuminance: Double? = null,
    val diagnostics: CameraReadingDiagnostics? = null,
)

data class CameraReadingDiagnostics(
    val cameraId: String,
    val imageTimestampNanos: Long,
    val exposureTimestampNanos: Long,
    val timestampDeltaNanos: Long,
    val aeState: Int?,
    val aeMode: Int?,
    val aeExposureCompensation: Int?,
    val captureIntent: Int?,
    val aeTargetFpsRange: String?,
    val postRawSensitivityBoost: Int?,
    val focalLength: Float?,
    val frameDurationNanos: Long?,
)

internal data class ImagePoint(val x: Float, val y: Float)

internal fun displayPointInCrop(
    x: Float,
    y: Float,
    cropLeft: Int,
    cropTop: Int,
    cropRight: Int,
    cropBottom: Int,
    rotationDegrees: Int,
): ImagePoint {
    val normalized = when (rotationDegrees) {
        90 -> ImagePoint(y, 1f - x)
        180 -> ImagePoint(1f - x, 1f - y)
        270 -> ImagePoint(1f - y, x)
        else -> ImagePoint(x, y)
    }
    return ImagePoint(
        cropLeft + normalized.x.coerceIn(0f, 1f) * (cropRight - cropLeft),
        cropTop + normalized.y.coerceIn(0f, 1f) * (cropBottom - cropTop),
    )
}

@androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
@OptIn(androidx.camera.core.ExperimentalSessionConfig::class)
class CameraMeterController(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val previewView: PreviewView,
    private val onReading: (RawCameraReading) -> Unit,
    private val onError: (String) -> Unit,
    private val onReflectiveReading: (ReflectiveMeterReading) -> Unit = {},
    private val onQuantumReading: (QuantumRawMeasurement) -> Unit = {},
    private val onMeasuringChange: (Boolean, String?) -> Unit = { _, _ -> },
) {
    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var preview: Preview? = null
    private var sessionConfig: SessionConfig? = null
    private var activeFrameRateRange: Range<Int>? = null
    private var imageAnalysis: ImageAnalysis? = null
    private var analysisExecutor: java.util.concurrent.ExecutorService? = null
    private var rawMeterExecutor: java.util.concurrent.ExecutorService? = null
    @Volatile private var fallbackAperture: Float? = null
    private val exposureHistory = java.util.ArrayDeque<LatestExposure>()
    @Volatile private var exposurePointX = 0.5f
    @Volatile private var exposurePointY = 0.5f
    private var mode: MeteringMode = MeteringMode.AVERAGE
    @Volatile private var exposureLocked = false
    @Volatile private var started = false
    private var lastReadingDispatchNanos = 0L
    @Volatile private var pendingMeasurements = 0
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var boundCameraId: String? = null
    @Volatile private var boundCameraSetup: ResolvedCameraSetup? = null
    @Volatile private var rawProfile: RawHardwareProfile? = null
    @Volatile private var savedPtcProfile: SavedPtcProfile? = null
    @Volatile private var rawInFlight = false
    @Volatile private var rawDisabledForSession = false
    @Volatile private var rawFailures = 0
    @Volatile private var verifiedConfig: VerifiedMeterConfig? = null
    @Volatile private var verifier: ReflectiveMeterVerifier? = null
    @Volatile private var verifiedInFlight = false
    @Volatile private var verifiedStartedNanos = 0L
    private var measurementSequence = 0L
    @Volatile private var activeMeasurementId = 0L
    @Volatile private var measurementStartedNanos = 0L
    private var verifiedFailures = 0
    private val verifiedTimeout = Runnable { onVerifiedTimeout() }

    fun updateSavedPtcProfile(profile: SavedPtcProfile?) {
        savedPtcProfile = profile
    }

    fun start(initialMode: MeteringMode) {
        started = true
        mode = initialMode
        lastReadingDispatchNanos = 0L
        Log.d(TAG, "phase=camera_start mode=$initialMode")
        val future = ProcessCameraProvider.getInstance(context)
        val mainExecutor = ContextCompat.getMainExecutor(context)
        future.addListener({
            runCatching {
                val cameraProvider = future.get()
                val selectedInfo = CameraSelector.DEFAULT_BACK_CAMERA
                    .filter(cameraProvider.availableCameraInfos)
                    .firstOrNull() ?: error("找不到后置摄像头")
                val logicalCameraId = Camera2CameraInfo.from(selectedInfo).cameraId
                val cameraXFrameRateRanges = selectedInfo.supportedFrameRateRanges
                    .map { it.lower..it.upper }
                Triple(cameraProvider, logicalCameraId, cameraXFrameRateRanges)
            }.onSuccess { (cameraProvider, logicalCameraId, cameraXFrameRateRanges) ->
                val cachedSetup = cameraSetupCache[logicalCameraId]
                if (cachedSetup != null) {
                    bindCamera(cameraProvider, logicalCameraId, cachedSetup)
                } else {
                    lensResolverExecutor.execute {
                        val setup = ResolvedCameraSetup(
                            fixedAperture = findFixedAperture(logicalCameraId),
                            preferredFpsRange = findPreferredPreviewFpsRange(
                                logicalCameraId,
                                cameraXFrameRateRanges,
                            ),
                            rawProfile = ShotNoiseRawMeter.probeHardwareProfile(context, logicalCameraId),
                        )
                        cameraSetupCache[logicalCameraId] = setup
                        mainExecutor.execute {
                            if (started) bindCamera(cameraProvider, logicalCameraId, setup)
                        }
                    }
                }
            }.onFailure {
                onError(it.message ?: "无法启动后置摄像头")
            }
        }, mainExecutor)
    }

    /**
     * Primary measurement trigger:
     *  1. If RAW_SENSOR + MANUAL_SENSOR is available (and not disabled due to cooked RAW),
     *     briefly pauses CameraX preview and runs ISO-free Quantum Shot-Noise RAW radiometry
     *     (auto-running one-time two-frame PTC on first use, or when [forceRecalibratePtc] is true).
     *  2. Otherwise falls back to Android 16 sensitivity-priority AE or system AE compatibility.
     */
    fun requestQuantumOrFallbackMeasurement(forceRecalibratePtc: Boolean = false) {
        if (rawInFlight || verifiedInFlight) return
        val profile = rawProfile
        if (profile != null && (!rawDisabledForSession || forceRecalibratePtc)) {
            if (forceRecalibratePtc) {
                rawDisabledForSession = false
                rawFailures = 0
            }
            startQuantumRawMeasurement(profile, forceRecalibratePtc)
        } else {
            requestVerifiedMeasurement()
        }
    }

    private fun startQuantumRawMeasurement(
        profile: RawHardwareProfile,
        forceRecalibratePtc: Boolean,
    ) {
        val camProvider = provider ?: run {
            onError("相机尚未就绪，请稍后再试")
            return
        }
        val id = beginMeasurement(if (forceRecalibratePtc) "quantum_ptc_recal" else "quantum_raw")
        rawInFlight = true
        val currentPtc = savedPtcProfile?.takeIf { it.isValidFor(profile.cameraId) && !forceRecalibratePtc }
        val statusText = if (currentPtc == null) "正在物理自测传感器…" else "RAW 测光中…"
        onMeasuringChange(true, statusText)

        val latestSeed = synchronized(exposureHistory) { exposureHistory.peekLast() }
        val snapMode = mode
        val snapX = exposurePointX
        val snapY = exposurePointY
        val snapViewW = previewView.width
        val snapViewH = previewView.height
        val snapDisplayRot = displayRotationDegrees()
        val snapCameraId = boundCameraId ?: profile.cameraId
        val snapSetup = boundCameraSetup

        // Release CameraX preview cleanly so Camera2 can open the sensor without conflict.
        runCatching { camProvider.unbindAll() }
        camera = null
        sessionConfig = null
        preview = null
        imageAnalysis = null

        val executor = rawMeterExecutor ?: Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "GuangXia-ShotNoiseRaw").apply { isDaemon = true }
        }.also { rawMeterExecutor = it }

        mainHandler.postDelayed({
            if (!started) {
                rawInFlight = false
                onMeasuringChange(false, null)
                return@postDelayed
            }
            executor.execute {
                val outcome = ShotNoiseRawMeter.measure(
                    context = context,
                    profile = profile,
                    savedPtc = currentPtc,
                    forceRecalibratePtc = forceRecalibratePtc,
                    mode = snapMode,
                    exposurePointX = snapX,
                    exposurePointY = snapY,
                    viewWidth = snapViewW,
                    viewHeight = snapViewH,
                    displayRotationDegrees = snapDisplayRot,
                    previewSeedExposureNanos = latestSeed?.exposureNanos,
                    previewSeedIso = latestSeed?.iso,
                )
                mainHandler.post {
                    rawInFlight = false
                    if (started && snapSetup != null) {
                        bindCamera(camProvider, snapCameraId, snapSetup)
                    }
                    when (outcome) {
                        is RawMeasureOutcome.Measured -> {
                            rawFailures = 0
                            outcome.reading.newPtcProfile?.let { newPtc ->
                                savedPtcProfile = newPtc
                                MeterLogStore.append(
                                    context,
                                    String.format(
                                        Locale.US,
                                        "PTC_CAL id=%d cam=%s calIso=%d gPerIso=%.6f fullWell=%.0f trueBaseIso=%.2f rho1=%.4f area=%.3fum2",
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
                            onMeasuringChange(false, null)
                            onQuantumReading(outcome.reading)
                        }
                        is RawMeasureOutcome.PtcRejected -> {
                            rawDisabledForSession = true
                            MeterLogStore.append(
                                context,
                                "PTC_REJECT id=$id cam=${profile.cameraId} rho1=${outcome.rho1} reason=${outcome.reason}; fallback=compat",
                            )
                            onMeasuringChange(false, null)
                            onError("传感器 RAW 自检未通过（${outcome.reason}），已切换兼容测光")
                            mainHandler.postDelayed({
                                if (started && camera != null) requestVerifiedMeasurement()
                            }, 350L)
                        }
                        is RawMeasureOutcome.Failed -> {
                            rawFailures += 1
                            if (rawFailures >= MAX_RAW_FAILURES) {
                                rawDisabledForSession = true
                            }
                            MeterLogStore.append(
                                context,
                                "RAW_FAIL id=$id cam=${profile.cameraId} failures=$rawFailures reason=${outcome.reason}; fallback=compat",
                            )
                            onMeasuringChange(false, null)
                            mainHandler.postDelayed({
                                if (started && camera != null) requestVerifiedMeasurement()
                            }, 350L)
                        }
                    }
                }
            }
        }, CAMERA_HANDOFF_DELAY_MILLIS)
    }

    /** Compatibility metering: take [sampleCount] consistent frames from the live preview stream. */
    fun requestMeasurement(sampleCount: Int = COMPATIBILITY_SAMPLE_COUNT) {
        beginMeasurement("compat")
        onMeasuringChange(true, "测光中…")
        startCompatibilityMeasurement(sampleCount, "direct")
    }

    private fun beginMeasurement(path: String): Long {
        val id = measurementSequence + 1L
        measurementSequence = id
        activeMeasurementId = id
        measurementStartedNanos = SystemClock.elapsedRealtimeNanos()
        Log.d(TAG, "phase=controller_request path=$path id=$id elapsedMs=0")
        return id
    }

    private fun startCompatibilityMeasurement(sampleCount: Int, reason: String) {
        pendingMeasurements = (pendingMeasurements + sampleCount.coerceIn(1, MAX_PENDING_MEASUREMENTS))
            .coerceAtMost(MAX_PENDING_MEASUREMENTS)
        Log.d(
            TAG,
            "phase=compat_armed id=$activeMeasurementId elapsedMs=${measurementElapsedMillis()} " +
                "reason=$reason pending=$pendingMeasurements",
        )
    }

    fun requestVerifiedMeasurement() {
        if (verifiedInFlight || rawInFlight) return
        beginMeasurement("verified")
        onMeasuringChange(true, "测光中…")
        val config = verifiedConfig
        if (config == null || camera == null || verifiedFailures >= MAX_VERIFIED_FAILURES) {
            startCompatibilityMeasurement(COMPATIBILITY_SAMPLE_COUNT, "verified_unavailable")
            return
        }
        verifiedInFlight = true
        verifiedStartedNanos = measurementStartedNanos
        verifier = ReflectiveMeterVerifier(
            cameraId = boundCameraId.orEmpty(),
            requestedSensitivity = config.fixedSensitivity,
            postRawBoostMustBeFixed = config.postRawBoostCanBeFixed,
        )
        applyMeteringMode()
        applyCameraRequestOptions()
        mainHandler.postDelayed(verifiedTimeout, VERIFIED_TIMEOUT_MILLIS)
    }

    private fun onVerifiedTimeout() {
        if (!verifiedInFlight) return
        verifiedFailures += 1
        endVerifiedMeasurement()
        startCompatibilityMeasurement(COMPATIBILITY_SAMPLE_COUNT, "verified_timeout")
    }

    private fun finishVerifiedMeasurement(reading: ReflectiveMeterReading) {
        if (!verifiedInFlight) return
        verifiedFailures = 0
        endVerifiedMeasurement()
        onMeasuringChange(false, null)
        onReflectiveReading(reading)
    }

    private fun endVerifiedMeasurement() {
        if (!verifiedInFlight) return
        verifiedInFlight = false
        verifier = null
        mainHandler.removeCallbacks(verifiedTimeout)
        applyCameraRequestOptions()
    }

    private fun measurementElapsedMillis(): Long =
        (SystemClock.elapsedRealtimeNanos() - measurementStartedNanos) / 1_000_000

    private fun displayRotationDegrees(): Int = when (previewView.display?.rotation) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }

    private fun bindCamera(cameraProvider: ProcessCameraProvider, logicalCameraId: String, setup: ResolvedCameraSetup) {
        if (!started) return
        Log.d(TAG, "phase=bind_start camera=$logicalCameraId rawReady=${setup.rawProfile != null}")
        runCatching {
            val builder = Preview.Builder().setResolutionSelector(previewResolutionSelector)
            val extender = Camera2Interop.Extender(builder)
            extender.setCaptureRequestOption(
                CaptureRequest.CONTROL_AE_MODE,
                CaptureRequest.CONTROL_AE_MODE_ON,
            )
            extender.setCaptureRequestOption(
                CaptureRequest.CONTROL_CAPTURE_INTENT,
                CaptureRequest.CONTROL_CAPTURE_INTENT_PREVIEW,
            )
            extender.setSessionCaptureCallback(object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                    val aperture = result.get(CaptureResult.LENS_APERTURE)
                        ?: fallbackAperture
                        ?: return
                    val exposureNanos = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
                        ?: return
                    val iso = result.get(CaptureResult.SENSOR_SENSITIVITY)
                        ?: return
                    if (exposureNanos <= 0 || iso <= 0 || aperture <= 0f) return
                    val seconds = exposureNanos / 1_000_000_000.0
                    val timestampNanos = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: 0L
                    val aePriorityMode = verifiedConfig?.priorityConfig?.let { result.getSafely(it.resultKey) }
                    val exposure = LatestExposure(
                        cameraId = logicalCameraId,
                        aperture = aperture.toDouble(),
                        exposureSeconds = seconds,
                        exposureNanos = exposureNanos,
                        iso = iso,
                        timestampNanos = timestampNanos,
                        aeState = result.get(CaptureResult.CONTROL_AE_STATE),
                        aePriorityMode = aePriorityMode,
                        aeMode = result.get(CaptureResult.CONTROL_AE_MODE),
                        aeExposureCompensation = result.get(CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION),
                        captureIntent = request.get(CaptureRequest.CONTROL_CAPTURE_INTENT),
                        aeTargetFpsRange = request.get(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE)?.toString(),
                        postRawSensitivityBoost = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                            result.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST)
                        } else {
                            null
                        },
                        focalLength = result.get(CaptureResult.LENS_FOCAL_LENGTH),
                        frameDurationNanos = result.get(CaptureResult.SENSOR_FRAME_DURATION),
                    )
                    synchronized(exposureHistory) {
                        exposureHistory.addLast(exposure)
                        while (exposureHistory.size > 12) exposureHistory.removeFirst()
                    }
                }
            })
            val builtPreview = builder.build().also { it.surfaceProvider = previewView.surfaceProvider }
            val builtAnalysis = ImageAnalysis.Builder()
                .setTargetResolution(Size(640, 480))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            val executor = analysisExecutor ?: Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "GuangXia-MeterAnalysis").apply { isDaemon = true }
            }.also { analysisExecutor = it }
            builtAnalysis.setAnalyzer(executor, ::analyzeImage)
            imageAnalysis = builtAnalysis

            val lockedSelector = CameraSelector.Builder()
                .addCameraFilter { cameraInfos ->
                    cameraInfos.filter { Camera2CameraInfo.from(it).cameraId == logicalCameraId }
                }
                .build()
            val configuredSession = SessionConfig.Builder(builtPreview, builtAnalysis).apply {
                previewView.viewPort?.let(::setViewPort)
            }.build()
            cameraProvider.unbindAll()
            val boundCamera = cameraProvider.bindToLifecycle(lifecycleOwner, lockedSelector, configuredSession)
            provider = cameraProvider
            camera = boundCamera
            preview = builtPreview
            sessionConfig = configuredSession
            activeFrameRateRange = null
            fallbackAperture = setup.fixedAperture
                ?: Camera2CameraInfo.from(boundCamera.cameraInfo)
                    .getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)
                    ?.firstOrNull()
            boundCameraId = logicalCameraId
            boundCameraSetup = setup
            rawProfile = setup.rawProfile
            verifiedConfig = null
            verifiedFailures = 0
            Log.d(TAG, "phase=bind_done camera=$logicalCameraId rawReady=${setup.rawProfile != null}")
            resolveVerifiedConfig(logicalCameraId)
            previewView.post {
                applyMeteringMode()
                applyCameraRequestOptions()
            }
        }.onFailure {
            onError(it.message ?: "无法启动后置摄像头")
        }
    }

    private fun resolveVerifiedConfig(cameraId: String) {
        lensResolverExecutor.execute {
            val config = runCatching {
                val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                verifiedMeterConfig(manager.getCameraCharacteristics(cameraId))
            }.getOrNull()
            if (!started) return@execute
            verifiedConfig = config
        }
    }

    fun setMode(value: MeteringMode) {
        if (mode == value && camera != null) return
        mode = value
        previewView.post { applyMeteringMode() }
    }

    fun setExposurePoint(x: Float, y: Float) {
        exposurePointX = x.coerceIn(0f, 1f)
        exposurePointY = y.coerceIn(0f, 1f)
        if (mode == MeteringMode.CENTER) previewView.post { applyMeteringMode() }
    }

    private fun applyMeteringMode() {
        val control = camera?.cameraControl ?: return
        if (mode == MeteringMode.AVERAGE) {
            control.cancelFocusAndMetering()
        } else {
            if (previewView.width <= 0 || previewView.height <= 0) {
                previewView.post { applyMeteringMode() }
                return
            }
            val point = previewView.meteringPointFactory.createPoint(
                previewView.width * exposurePointX,
                previewView.height * exposurePointY,
                0.15f,
            )
            val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AE)
                .disableAutoCancel()
                .build()
            control.startFocusAndMetering(action)
        }
    }

    fun setExposureLocked(locked: Boolean) {
        exposureLocked = locked
        applyCameraRequestOptions()
    }

    private fun applyCameraRequestOptions() {
        val control = camera?.cameraControl ?: return
        Camera2CameraControl.from(control).setCaptureRequestOptions(buildCaptureRequestOptions())
    }

    private fun buildCaptureRequestOptions(): CaptureRequestOptions {
        val verified = verifiedConfig?.takeIf { verifiedInFlight }
        val builder = CaptureRequestOptions.Builder()
            .setCaptureRequestOption(
                CaptureRequest.CONTROL_AE_LOCK,
                exposureLocked && verified == null,
            )
            .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            .setCaptureRequestOption(
                CaptureRequest.CONTROL_CAPTURE_INTENT,
                CaptureRequest.CONTROL_CAPTURE_INTENT_PREVIEW,
            )
        if (verified != null) {
            builder.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, verified.fixedSensitivity)
            builder.setCaptureRequestOption(verified.priorityConfig.requestKey, AE_SENSITIVITY_PRIORITY)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && verified.postRawBoostCanBeFixed) {
                builder.setCaptureRequestOption(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST, 100)
            }
        }
        return builder.build()
    }

    fun stop() {
        started = false
        sessionConfig?.let { provider?.unbind(it) } ?: preview?.let { provider?.unbind(it) }
        sessionConfig = null
        preview = null
        imageAnalysis = null
        camera = null
        activeFrameRateRange = null
        fallbackAperture = null
        synchronized(exposureHistory) { exposureHistory.clear() }
        analysisExecutor?.shutdownNow()
        analysisExecutor = null
        rawMeterExecutor?.shutdownNow()
        rawMeterExecutor = null
        lastReadingDispatchNanos = 0L
        pendingMeasurements = 0
        mainHandler.removeCallbacks(verifiedTimeout)
        verifiedInFlight = false
        rawInFlight = false
        onMeasuringChange(false, null)
        verifier = null
        verifiedConfig = null
        rawProfile = null
        boundCameraId = null
        boundCameraSetup = null
        verifiedFailures = 0
    }

    private fun analyzeImage(image: ImageProxy) {
        try {
            if (rawInFlight) return
            val imageTimestampNanos = image.imageInfo.timestamp
            val exposure = exposureFor(imageTimestampNanos) ?: return
            if (verifiedInFlight) {
                acceptVerifiedSample(image, exposure, imageTimestampNanos)
                return
            }
            val now = SystemClock.elapsedRealtimeNanos()
            if (now - lastReadingDispatchNanos < READING_DISPATCH_INTERVAL_NANOS) return
            val luminance = sampleMeteringRegion(image)
            if (!luminance.isFinite() || luminance <= 0.0) return
            lastReadingDispatchNanos = now
            val timestampDeltaNanos = if (imageTimestampNanos > 0L && exposure.timestampNanos > 0L) {
                abs(exposure.timestampNanos - imageTimestampNanos)
            } else {
                -1L
            }
            val status = when {
                exposure.exposureSeconds >= 0.5 || exposure.iso >= 6400 -> ReadingStatus.TOO_DARK
                exposure.exposureSeconds <= 1.0 / 16_000.0 && exposure.iso <= 64 -> ReadingStatus.TOO_BRIGHT
                else -> ReadingStatus.NORMAL
            }
            if (pendingMeasurements <= 0) return
            if (!isAeStateUsable(exposure.aeState)) return
            pendingMeasurements -= 1
            if (pendingMeasurements == 0) {
                mainHandler.post { onMeasuringChange(false, null) }
            }
            onReading(
                RawCameraReading(
                    aperture = exposure.aperture,
                    exposureSeconds = exposure.exposureSeconds,
                    iso = exposure.iso,
                    status = status,
                    regionLuminance = luminance,
                    diagnostics = CameraReadingDiagnostics(
                        cameraId = exposure.cameraId,
                        imageTimestampNanos = imageTimestampNanos,
                        exposureTimestampNanos = exposure.timestampNanos,
                        timestampDeltaNanos = timestampDeltaNanos,
                        aeState = exposure.aeState,
                        aeMode = exposure.aeMode,
                        aeExposureCompensation = exposure.aeExposureCompensation,
                        captureIntent = exposure.captureIntent,
                        aeTargetFpsRange = exposure.aeTargetFpsRange,
                        postRawSensitivityBoost = exposure.postRawSensitivityBoost,
                        focalLength = exposure.focalLength,
                        frameDurationNanos = exposure.frameDurationNanos,
                    ),
                ),
            )
        } finally {
            image.close()
        }
    }

    private fun acceptVerifiedSample(
        image: ImageProxy,
        exposure: LatestExposure,
        imageTimestampNanos: Long,
    ) {
        val activeVerifier = verifier ?: return
        val luminance = sampleMeteringRegion(image)
        if (!luminance.isFinite() || luminance <= 0.0) return
        val sample = ReflectiveSample(
            timestampNanos = exposure.timestampNanos,
            aperture = exposure.aperture,
            exposureNanos = exposure.exposureNanos,
            sensitivity = exposure.iso,
            postRawBoost = exposure.postRawSensitivityBoost,
            aeState = exposure.aeState,
            aePriorityMode = exposure.aePriorityMode,
            averageY = luminance,
            timestampDeltaNanos = if (imageTimestampNanos > 0L && exposure.timestampNanos > 0L) {
                abs(exposure.timestampNanos - imageTimestampNanos)
            } else {
                -1L
            },
        )
        val verdict = activeVerifier.accept(sample)
        if (verdict is ReflectiveVerdict.Complete) {
            mainHandler.post { finishVerifiedMeasurement(verdict.reading) }
        }
    }

    private fun sampleMeteringRegion(image: ImageProxy): Double {
        val crop = image.cropRect
        val point = displayPointInCrop(
            exposurePointX,
            exposurePointY,
            crop.left,
            crop.top,
            crop.right,
            crop.bottom,
            image.imageInfo.rotationDegrees,
        )
        val rect = if (mode == MeteringMode.AVERAGE) {
            android.graphics.Rect(crop)
        } else {
            val halfWidth = crop.width() * 0.075f
            val halfHeight = crop.height() * 0.075f
            android.graphics.Rect(
                (point.x - halfWidth).roundToInt().coerceIn(crop.left, crop.right - 1),
                (point.y - halfHeight).roundToInt().coerceIn(crop.top, crop.bottom - 1),
                (point.x + halfWidth).roundToInt().coerceIn(crop.left + 1, crop.right),
                (point.y + halfHeight).roundToInt().coerceIn(crop.top + 1, crop.bottom),
            ).also {
                if (it.right <= it.left) it.right = (it.left + 1).coerceAtMost(crop.right)
                if (it.bottom <= it.top) it.bottom = (it.top + 1).coerceAtMost(crop.bottom)
            }
        }
        return averageY(image, rect)
    }

    private fun averageY(image: ImageProxy, rect: android.graphics.Rect): Double {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val step = sqrt((rect.width().toDouble() * rect.height() / 20_000.0))
            .roundToInt()
            .coerceAtLeast(1)
        var sum = 0L
        var count = 0L
        var y = rect.top
        while (y < rect.bottom) {
            val rowStart = y * plane.rowStride
            var x = rect.left
            while (x < rect.right) {
                val index = rowStart + x * plane.pixelStride
                if (index in 0 until buffer.capacity()) {
                    sum += buffer.get(index).toInt() and 0xFF
                    count++
                }
                x += step
            }
            y += step
        }
        return if (count == 0L) 0.0 else sum.toDouble() / count
    }

    private fun exposureFor(imageTimestampNanos: Long): LatestExposure? = synchronized(exposureHistory) {
        if (exposureHistory.isEmpty()) return@synchronized null
        if (imageTimestampNanos <= 0L) return@synchronized exposureHistory.peekLast()
        val closest = exposureHistory.minByOrNull { exposure ->
            if (exposure.timestampNanos <= 0L) Long.MAX_VALUE
            else abs(exposure.timestampNanos - imageTimestampNanos)
        } ?: return@synchronized null
        if (closest.timestampNanos <= 0L) return@synchronized null
        closest.takeIf {
            isExposureTimestampMatch(
                imageTimestampNanos,
                it.timestampNanos,
                MAX_EXPOSURE_IMAGE_DELTA_NANOS,
            )
        }
    }

    private data class ResolvedCameraSetup(
        val fixedAperture: Float?,
        val preferredFpsRange: Range<Int>?,
        val rawProfile: RawHardwareProfile?,
    )

    private data class LatestExposure(
        val cameraId: String,
        val aperture: Double,
        val exposureSeconds: Double,
        val exposureNanos: Long,
        val iso: Int,
        val timestampNanos: Long,
        val aeState: Int?,
        val aePriorityMode: Int?,
        val aeMode: Int?,
        val aeExposureCompensation: Int?,
        val captureIntent: Int?,
        val aeTargetFpsRange: String?,
        val postRawSensitivityBoost: Int?,
        val focalLength: Float?,
        val frameDurationNanos: Long?,
    )

    private fun findFixedAperture(cameraId: String): Float? = runCatching {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        manager.getCameraCharacteristics(cameraId)
            .get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)
            ?.firstOrNull()
    }.getOrNull()

    private fun findPreferredPreviewFpsRange(
        cameraId: String,
        cameraXFrameRateRanges: List<IntRange>,
    ): Range<Int>? = runCatching {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val hardwareRanges = manager.getCameraCharacteristics(cameraId)
            .get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.map { it.lower..it.upper }
            .orEmpty()
        val compatibleRanges = if (cameraXFrameRateRanges.isEmpty()) {
            hardwareRanges
        } else {
            hardwareRanges.filter { it in cameraXFrameRateRanges }
        }
        val selected = selectSmoothPreviewFpsRange(compatibleRanges) ?: return@runCatching null
        Range(selected.first, selected.last)
    }.getOrNull()

    private companion object {
        const val CAMERA_HANDOFF_DELAY_MILLIS = 120L
        const val MAX_RAW_FAILURES = 2
        const val MAX_PENDING_MEASUREMENTS = 3
        const val COMPATIBILITY_SAMPLE_COUNT = 3
        const val MAX_EXPOSURE_IMAGE_DELTA_NANOS = 100_000_000L
        const val READING_DISPATCH_INTERVAL_NANOS = 33_000_000L
        const val VERIFIED_TIMEOUT_MILLIS = 1_500L
        const val MAX_VERIFIED_FAILURES = 2
        const val TAG = "GuangXiaMeter"
        val previewResolutionSelector: ResolutionSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(
                ResolutionStrategy(
                    Size(1280, 720),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                ),
            )
            .build()
        val lensResolverExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "GuangXia-LensResolver").apply { isDaemon = true }
        }
        val cameraSetupCache = ConcurrentHashMap<String, ResolvedCameraSetup>()
    }
}

internal fun isExposureTimestampMatch(
    imageTimestampNanos: Long,
    exposureTimestampNanos: Long,
    maximumDeltaNanos: Long = 100_000_000L,
): Boolean = imageTimestampNanos > 0L &&
    exposureTimestampNanos > 0L &&
    abs(imageTimestampNanos - exposureTimestampNanos) <= maximumDeltaNanos

internal fun selectSmoothPreviewFpsRange(ranges: List<IntRange>): IntRange? {
    ranges.firstOrNull { it.first == 30 && it.last == 30 }?.let { return it }
    return ranges
        .asSequence()
        .filter { it.first >= 30 && it.last <= 60 }
        .minWithOrNull(compareBy<IntRange> { it.first }.thenByDescending { it.last })
}
