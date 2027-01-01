package com.guangxia.filmtools.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max

/**
 * P0 probe for the metering-v2 design (`docs/metering-v2-design.md`, section 9.1).
 *
 * Answers, on real hardware, the four questions the capability dump cannot:
 *
 *  1. does the HAL honor manual ISO / exposure time in a repeating request,
 *  2. how many frames a change takes to settle,
 *  3. where the exposure-time axis is clamped while streaming,
 *  4. is the luma response monotonic, and can RAW frames be received.
 *
 * Results go to logcat under [TAG] and to a file in the app's external files dir so a run
 * can be pulled off the device without a logcat capture.
 *
 * Diagnostic only: nothing here is wired into the app.
 */
@SuppressLint("MissingPermission")
@RunWith(AndroidJUnit4::class)
class ManualExposureProbeTest {

    private val logBuffer = StringBuilder()

    private fun log(line: String) {
        Log.i(TAG, line)
        logBuffer.append(line).append('\n')
    }

    @Test
    fun manualExposureProbe() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val cameraId = chooseCamera(manager)

        log("=== exposure probe start camera=$cameraId build=${Build.DISPLAY} ===")
        dumpCharacteristics(manager, cameraId)

        val (yuvWidth, yuvHeight) = pickYuvSize(manager, cameraId)
        log("yuvSize=${yuvWidth}x$yuvHeight")

        val thread = HandlerThread("GuangXiaProbe").apply { start() }
        val handler = Handler(thread.looper)
        val reader = ImageReader.newInstance(yuvWidth, yuvHeight, ImageFormat.YUV_420_888, 3)
        val stats = LumaStats()
        reader.setOnImageAvailableListener({ r -> stats.consume(r) }, handler)

        var device: CameraDevice? = null
        var session: CameraCaptureSession? = null
        try {
            device = openCamera(manager, cameraId, handler)
            session = createSession(device, listOf(reader.surface), handler)
            val controller = ProbeController(
                session = session,
                device = device,
                handler = handler,
                characteristics = manager.getCameraCharacteristics(cameraId),
                targets = listOf(reader.surface),
                log = ::log,
            )
            controller.probeExposureAxis(stats)
            controller.probeGainAxis(stats)
        } catch (t: Throwable) {
            log("probe=FAILED ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            runCatching { session?.close() }
            runCatching { device?.close() }
            runCatching { reader.close() }
            thread.quitSafely()
        }

        writeReport(context)
    }

    @Test
    fun rawStreamProbe() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val cameraId = chooseCamera(manager)
        val rawSizes = manager.getCameraCharacteristics(cameraId)
            .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.RAW_SENSOR)
            ?.toList()
            .orEmpty()

        log("=== raw probe start camera=$cameraId rawSizes=$rawSizes ===")
        if (rawSizes.isEmpty()) {
            log("raw=UNAVAILABLE (no RAW_SENSOR sizes)")
            writeReport(context)
            return
        }

        val size = rawSizes.first()
        val thread = HandlerThread("GuangXiaRawProbe").apply { start() }
        val handler = Handler(thread.looper)
        val rawReader = ImageReader.newInstance(size.width, size.height, ImageFormat.RAW_SENSOR, 2)
        val (yuvWidth, yuvHeight) = pickYuvSize(manager, cameraId)
        val yuvReader = ImageReader.newInstance(yuvWidth, yuvHeight, ImageFormat.YUV_420_888, 2)
        val rawStats = RawStats()
        rawReader.setOnImageAvailableListener({ r -> rawStats.consume(r) }, handler)

        var device: CameraDevice? = null
        var session: CameraCaptureSession? = null
        try {
            device = openCamera(manager, cameraId, handler)
            session = createSession(device, listOf(rawReader.surface, yuvReader.surface), handler)
            val controller = ProbeController(
                session = session,
                device = device,
                handler = handler,
                characteristics = manager.getCameraCharacteristics(cameraId),
                targets = listOf(rawReader.surface),
                log = ::log,
            )
            val applied = controller.hold(
                stats = null,
                iso = 400,
                exposureNanos = 10_000_000L,
                frames = 3,
            )
            Thread.sleep(300)
            log(
                "raw probe applied iso=${applied.iso} t=${fmtMs(applied.exposureNanos)} " +
                    "fd=${fmtMs(applied.frameDurationNanos)} rawFrames=${rawStats.count} " +
                    "rawMean=${rawStats.mean()} rawStride=${rawStats.describe()}",
            )
        } catch (t: Throwable) {
            log("raw=FAILED ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            runCatching { session?.close() }
            runCatching { device?.close() }
            runCatching { rawReader.close() }
            runCatching { yuvReader.close() }
            thread.quitSafely()
        }

        writeReport(context)
    }

    @Test
    fun gainAxisSelfCheck() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val cameraId = chooseCamera(manager)

        log("=== gain-axis self check camera=$cameraId ===")
        val (yuvWidth, yuvHeight) = pickYuvSize(manager, cameraId)
        val thread = HandlerThread("GuangXiaGainProbe").apply { start() }
        val handler = Handler(thread.looper)
        val reader = ImageReader.newInstance(yuvWidth, yuvHeight, ImageFormat.YUV_420_888, 3)
        val stats = LumaStats()
        reader.setOnImageAvailableListener({ r -> stats.consume(r) }, handler)

        var device: CameraDevice? = null
        var session: CameraCaptureSession? = null
        try {
            device = openCamera(manager, cameraId, handler)
            session = createSession(device, listOf(reader.surface), handler)
            val controller = ProbeController(
                session = session,
                device = device,
                handler = handler,
                characteristics = manager.getCameraCharacteristics(cameraId),
                targets = listOf(reader.surface),
                log = ::log,
            )

            val base = controller.findMidGrayExposure(stats, GAIN_BASE_NANOS)
            log("base exposure at ISO $BASE_ISO for mid-scale: ${fmtMs(base)} ms")

            // Same sensor signal, several (ISO, t) pairs. Honest gain + fixed tone curve =>
            // identical luma. 6400 is the declared analog ceiling; 12800/19200 are digital,
            // which is exactly where the compatibility path's dark-scene readings sat
            // (ISO 7681-9962 in the field log), so the convention is checked across the
            // analog/digital boundary. Refs bracket the run so scene drift is visible.
            val order = listOf(
                "ref-A" to (BASE_ISO to base),
                "iso400" to (400 to base / 4),
                "iso1600" to (1600 to base / 16),
                "iso6400" to (6400 to base / 64),
                "iso12800" to (12800 to base / 128),
                "iso19200" to (19200 to base / 192),
                "ref-B" to (BASE_ISO to base),
                "iso19200-r" to (19200 to base / 192),
                "iso12800-r" to (12800 to base / 128),
                "iso6400-r" to (6400 to base / 64),
                "ref-C" to (BASE_ISO to base),
            )
            log("kind  iso  t_ms  applied_iso  applied_t_ms  luma")
            for ((name, pair) in order) {
                val (iso, nanos) = pair
                val applied = controller.hold(stats, iso, nanos, frames = 3)
                log(
                    "$name  $iso  ${fmtMs(nanos)}  ${applied.iso}  " +
                        "${fmtMs(applied.exposureNanos)}  ${stats.snapshot()}",
                )
            }
        } catch (t: Throwable) {
            log("gainSelfCheck=FAILED ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            runCatching { session?.close() }
            runCatching { device?.close() }
            runCatching { reader.close() }
            thread.quitSafely()
        }

        writeReport(context)
    }

    /**
     * Measures the same scene through both channels at once: the ISP tone-mapped YUV that the
     * app's current design relies on, and the pre-ISP linear RAW.
     *
     * RAW is the internal reference. If the vendor tone curve were a fixed function of the
     * sensor signal, the EV each channel reports would differ by a constant (the mid-gray
     * target choice) no matter how bright the scene is. A *varying* difference is direct
     * evidence of scene-adaptive ISP processing, which is what the field reports of
     * "overexposed by a non-constant number of stops" imply.
     */
    @Test
    fun rawVsYuvProbe() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val cameraId = chooseCamera(manager)
        val chars = manager.getCameraCharacteristics(cameraId)
        val rawSizes = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.RAW_SENSOR)
            ?.toList()
            .orEmpty()
        if (rawSizes.isEmpty()) {
            log("raw=UNAVAILABLE")
            writeReport(context)
            return
        }

        val size = rawSizes.first()
        val (yuvWidth, yuvHeight) = pickYuvSize(manager, cameraId)
        val thread = HandlerThread("GuangXiaRawYuv").apply { start() }
        val handler = Handler(thread.looper)
        val rawReader = ImageReader.newInstance(size.width, size.height, ImageFormat.RAW_SENSOR, 2)
        val yuvReader = ImageReader.newInstance(yuvWidth, yuvHeight, ImageFormat.YUV_420_888, 3)
        val rawStats = RawStats(blackLevel = RAW_BLACK)
        val lumaStats = LumaStats()
        rawReader.setOnImageAvailableListener({ r -> rawStats.consume(r) }, handler)
        yuvReader.setOnImageAvailableListener({ r -> lumaStats.consume(r) }, handler)

        var device: CameraDevice? = null
        var session: CameraCaptureSession? = null
        try {
            device = openCamera(manager, cameraId, handler)
            session = createSession(device, listOf(rawReader.surface, yuvReader.surface), handler)
            val controller = ProbeController(
                session = session,
                device = device,
                handler = handler,
                characteristics = chars,
                targets = listOf(rawReader.surface, yuvReader.surface),
                log = ::log,
            )
            val aperture = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)
                ?.firstOrNull()?.toDouble() ?: 1.6
            log("=== raw vs yuv: iso=$RAWYUV_ISO aperture=$aperture black=$RAW_BLACK white=$RAW_WHITE ===")
            log("${rawStatsFormatHeader()}")
            val samples = mutableListOf<Triple<Long, Double, Double>>()
            for (nanos in RAWYUV_STEPS_NANOS) {
                rawStats.reset()
                lumaStats.reset()
                val applied = controller.hold(lumaStats, RAWYUV_ISO, nanos, frames = 3)
                Thread.sleep(250)
                val raw = rawStats.greenSignal()
                val yuv = lumaStats.median()
                samples += Triple(applied.exposureNanos, raw, yuv)
                log("${fmtMs(applied.exposureNanos)}  ${fmt(raw)}  ${fmt(yuv)}  rawFrames=${rawStats.count}")
            }
            analyseRawVsYuv(samples, RAWYUV_ISO, aperture)
        } catch (t: Throwable) {
            log("rawVsYuv=FAILED ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            runCatching { session?.close() }
            runCatching { device?.close() }
            runCatching { rawReader.close() }
            runCatching { yuvReader.close() }
            thread.quitSafely()
        }

        writeReport(context)
    }

    private fun rawStatsFormatHeader(): String = "t_ms  raw_signal(black-sub)  yuv_median"

    private fun analyseRawVsYuv(samples: List<Triple<Long, Double, Double>>, iso: Int, aperture: Double) {
        val fullRange = RAW_WHITE - RAW_BLACK
        // Points whose metering region is already clipping would bias a linear fit low, so keep
        // only a safe middle band of the RAW range.
        val usable = samples
            .filter { it.second.isFinite() && it.second > 1.0 && it.second < 0.55 * fullRange }
            .sortedBy { it.first }
        log("--- analysis (iso=$iso, aperture=$aperture, usable raw points=${usable.size}) ---")
        for ((t, raw, _) in usable) {
            log("  slope@t=%s -> %.0f DN/s".format(fmtMs(t), raw / (t / 1_000_000_000.0)))
        }
        if (usable.size < 2) {
            log("not enough unsaturated RAW points; need a different light level")
            return
        }
        // Theil-Sen: median of all pairwise slopes, robust against any residual clipping.
        val pairwise = mutableListOf<Double>()
        for (i in usable.indices) {
            for (j in i + 1 until usable.size) {
                val dt = (usable[j].first - usable[i].first) / 1_000_000_000.0
                if (dt > 0) pairwise += (usable[j].second - usable[i].second) / dt
            }
        }
        val slope = pairwise.sorted()[pairwise.size / 2]
        val targetSignal = RAW_GRAY_FRACTION * fullRange
        val tRawSeconds = targetSignal / slope
        val evRaw = log2(aperture * aperture * 100.0 / (tRawSeconds * iso))

        val yuvTarget = 118.0
        val tYuvSeconds = solveExposureForLuma(samples, yuvTarget)
        val evYuv = if (tYuvSeconds == null) Double.NaN else {
            log2(aperture * aperture * 100.0 / (tYuvSeconds * iso))
        }

        log("raw slope (Theil-Sen) = %.0f DN/s over %d pairs".format(slope, pairwise.size))
        log("raw target signal (%.0f%% of range) = %.1f DN -> t* = %s".format(
            RAW_GRAY_FRACTION * 100, targetSignal, fmtMs((tRawSeconds * 1e9).toLong())))
        log("median luma at that raw target = %s".format(
            samples.sortedBy { it.second }
                .minByOrNull { kotlin.math.abs(it.second - targetSignal) }
                ?.let { fmt(it.third) } ?: "n/a"))
        log("EV100 from RAW  = %.3f".format(evRaw))
        log(
            "EV100 from YUV  = %s  (at median Y=%.0f, t* = %s)".format(
                if (evYuv.isNaN()) "n/a" else "%.3f".format(evYuv),
                yuvTarget,
                if (tYuvSeconds == null) "n/a" else fmtMs((tYuvSeconds * 1e9).toLong()),
            ),
        )
        if (!evYuv.isNaN()) {
            log("YUV - RAW = %+.3f stops  (tone curve + target choice)".format(evYuv - evRaw))
        }
    }

    /** Log-log interpolation of the exposure that puts median luma at [target]. */
    private fun solveExposureForLuma(samples: List<Triple<Long, Double, Double>>, target: Double): Double? {
        val points = samples.filter { it.third.isFinite() && it.third > 1.0 }.sortedBy { it.first }
        for (i in 0 until points.size - 1) {
            val (t1, _, y1) = points[i]
            val (t2, _, y2) = points[i + 1]
            if (y1 <= target && target <= y2 && y1 > 0.0) {
                val fraction = (kotlin.math.ln(target) - kotlin.math.ln(y1)) /
                    (kotlin.math.ln(y2) - kotlin.math.ln(y1))
                val logT = kotlin.math.ln(t1.toDouble()) + fraction * (kotlin.math.ln(t2.toDouble()) - kotlin.math.ln(t1.toDouble()))
                return kotlin.math.exp(logT) / 1_000_000_000.0
            }
        }
        return null
    }

    /**
     * Is the ambient light sensor usable as a second, absolutely-calibrated photometric channel?
     *
     * The ALS is factory-calibrated per unit and measures *incident* illuminance, so it does not
     * go through the camera AE, the ISO convention or the vendor tone curve at all. If its offset
     * from the camera reading is stable, it can anchor the camera's unknown absolute scale with
     * no user calibration.
     *
     * Phase 1 (this method) only asks whether it produces sane lux at all.
     */
    @Test
    fun ambientLightProbe() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager

        log("=== ambient light sensors ===")
        val candidates = manager.getSensorList(Sensor.TYPE_ALL).filter {
            it.type == Sensor.TYPE_LIGHT ||
                it.name.contains("light", ignoreCase = true) ||
                runCatching { it.stringType.contains("light", ignoreCase = true) }.getOrDefault(false)
        }
        candidates.forEach { sensor ->
            log(
                "candidate name='${sensor.name}' vendor='${sensor.vendor}' type=${sensor.type} " +
                    "stringType=${runCatching { sensor.stringType }.getOrDefault("?")} " +
                    "maxRange=${sensor.maximumRange} resolution=${sensor.resolution} " +
                    "minDelay=${sensor.minDelay} maxDelay=${sensor.maxDelay} " +
                    "wakeUp=${runCatching { sensor.isWakeUpSensor }.getOrDefault(false)}",
            )
        }
        log("default TYPE_LIGHT = '${manager.getDefaultSensor(Sensor.TYPE_LIGHT)?.name ?: "null"}'")

        // Subscribing to a vendor fused sensor can block indefinitely, so every registration runs
        // on its own daemon thread and the test never joins it.
        candidates.forEach { sensor ->
            val samples = java.util.Collections.synchronizedList(mutableListOf<String>())
            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    samples += "%d [%s]".format(
                        event.timestamp,
                        event.values.joinToString(", ") { "%.4f".format(it) },
                    )
                }

                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            }
            val registered = java.util.concurrent.atomic.AtomicBoolean(false)
            val started = java.util.concurrent.atomic.AtomicBoolean(false)
            Thread {
                started.set(true)
                runCatching {
                    registered.set(manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL))
                }
            }.apply { isDaemon = true; name = "als-probe-${sensor.type}" }.start()

            Thread.sleep(SENSOR_WINDOW_MILLIS)

            val timedOut = !started.get()
            log(
                "sensor '${sensor.name}' type=${sensor.type} registered=${registered.get()} " +
                    "events=${samples.size} subscribeStuck=${!registered.get() && !timedOut}",
            )
            samples.take(6).forEach { log("    $it") }
            val luxes = samples.mapNotNull {
                it.substringAfter("[").substringBefore("]").split(",").firstOrNull()
                    ?.trim()?.toDoubleOrNull()
            }
            if (luxes.isNotEmpty()) {
                val sorted = luxes.sorted()
                log(
                    "    lux[0]: n=${sorted.size} min=%.2f med=%.2f max=%.2f".format(
                        sorted.first(), sorted[sorted.size / 2], sorted.last(),
                    ),
                )
            }
            if (registered.get()) {
                Thread { runCatching { manager.unregisterListener(listener) } }
                    .apply { isDaemon = true }.start()
            }
        }

        writeReport(context)
    }

    /**
     * Paired run: camera (AE on, i.e. exactly what the shipping app reads) and the ambient light
     * sensor sampled together. The user changes the room light part-way through.
     *
     * If `EV(camera) - EV(ALS)` stays constant across the change, the ALS can anchor the camera's
     * absolute scale; if it drifts with illumination, it cannot.
     */
    @Test
    fun lightFusionProbe() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val light = sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT)
        val als = java.util.Collections.synchronizedList(mutableListOf<Pair<Long, Double>>())
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (event.sensor.type == Sensor.TYPE_LIGHT && event.values.isNotEmpty()) {
                    als += event.timestamp to event.values[0].toDouble()
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (light != null) sensorManager.registerListener(listener, light, SensorManager.SENSOR_DELAY_GAME)

        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val cameraId = chooseCamera(manager)
        val chars = manager.getCameraCharacteristics(cameraId)
        val aperture = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.firstOrNull()?.toDouble() ?: 1.6
        val (yuvWidth, yuvHeight) = pickYuvSize(manager, cameraId)

        log("=== light fusion probe camera=$cameraId aperture=$aperture als=${light?.name ?: "none"} ===")
        log("t_s  camera_ev  als_lux  als_ev  yuv_median  iso  exposure_ms")

        val thread = HandlerThread("GuangXiaFusion").apply { start() }
        val handler = Handler(thread.looper)
        val reader = ImageReader.newInstance(yuvWidth, yuvHeight, ImageFormat.YUV_420_888, 3)
        val luma = LumaStats()
        reader.setOnImageAvailableListener({ r -> luma.consume(r) }, handler)

        var device: CameraDevice? = null
        var session: CameraCaptureSession? = null
        val latest = java.util.concurrent.atomic.AtomicReference<Array<Double>>()
        try {
            device = openCamera(manager, cameraId, handler)
            session = createSession(device, listOf(reader.surface), handler)
            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(reader.surface)
                set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            }
            session.setRepeatingRequest(builder.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    s: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult,
                ) {
                    val t = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return
                    val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: return
                    if (t <= 0 || iso <= 0) return
                    val exposureSeconds = t / 1_000_000_000.0
                    val ev = log2(aperture * aperture * 100.0 / (exposureSeconds * iso))
                    latest.set(arrayOf(ev, iso.toDouble(), exposureSeconds * 1000.0))
                }
            }, handler)

            val started = android.os.SystemClock.elapsedRealtime()
            while (android.os.SystemClock.elapsedRealtime() - started < FUSION_WINDOW_MILLIS) {
                Thread.sleep(FUSION_SAMPLE_MILLIS)
                val snapshot = latest.get()
                val elapsed = (android.os.SystemClock.elapsedRealtime() - started) / 1000.0
                val alsValue = synchronized(als) { als.lastOrNull()?.second }
                val evCam = snapshot?.get(0)
                val evAls = alsValue?.takeIf { it > 0 }?.let { log2(it / INCIDENT_LUX_PER_EV100) }
                val median = luma.median()
                luma.reset()
                log(
                    "%.1f  %s  %s  %s  %s  %s  %s".format(
                        elapsed,
                        evCam?.let { "%.3f".format(it) } ?: "n/a",
                        alsValue?.let { "%.1f".format(it) } ?: "n/a",
                        evAls?.let { "%.3f".format(it) } ?: "n/a",
                        if (median.isNaN()) "n/a" else "%.1f".format(median),
                        snapshot?.get(1)?.let { "%.0f".format(it) } ?: "n/a",
                        snapshot?.get(2)?.let { "%.2f".format(it) } ?: "n/a",
                    ),
                )
            }
        } catch (t: Throwable) {
            log("lightFusion=FAILED ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            runCatching { session?.close() }
            runCatching { device?.close() }
            runCatching { reader.close() }
            thread.quitSafely()
            if (light != null) runCatching { sensorManager.unregisterListener(listener) }
        }

        writeReport(context)
    }

    /**
     * The saturation anchor (design "D1").
     *
     * Instead of asking what exposure the camera *likes*, this asks a physical question: at what
     * exposure does the sensor fill up? ISO 12232 defines a camera's ISO number by exactly that:
     *
     *     S_sat = 78 / H_sat           H_sat = focal-plane exposure at saturation, lux-seconds
     *     H     = pi * L * t / (4N^2)  L = scene luminance, t = exposure time, N = f-number
     *
     * so      L     = 99.3 * N^2 / (S * t_sat)
     *         EV100 = log2(8 * L) = log2(794.5 * N^2 / (S * t_sat))
     *
     * RAW is linear below the knee, so t_sat comes from extrapolating the measured slope to the
     * white level - the sensor never has to actually clip. No gray card, no reference meter, no
     * user calibration, and no dependence on the vendor tone curve or the AE target.
     *
     * The one residual unknown is which ISO 12232 convention the OEM declared: if the number is
     * SOS rather than S_sat, S_sat is 1.40x larger and the answer drops by 0.49 stops. Both are
     * printed, alongside the EV the shipping app would read off the AE in the same session.
     */
    @Test
    fun saturationAnchorProbe() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val cameraId = chooseCamera(manager)
        val chars = manager.getCameraCharacteristics(cameraId)
        val rawSizes = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.RAW_SENSOR)
            ?.toList()
            .orEmpty()
        if (rawSizes.isEmpty()) {
            log("saturationAnchor: no RAW support")
            writeReport(context)
            return
        }

        val aperture = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)
            ?.firstOrNull()?.toDouble() ?: 1.6
        val whiteLevel = (chars.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 1023).toDouble()
        val blackLevel = runCatching {
            chars.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)?.getOffsetForIndex(0, 0)?.toDouble()
        }.getOrNull() ?: 64.0
        val fullRange = whiteLevel - blackLevel

        val size = rawSizes.first()
        val thread = HandlerThread("GuangXiaSat").apply { start() }
        val handler = Handler(thread.looper)
        val rawReader = ImageReader.newInstance(size.width, size.height, ImageFormat.RAW_SENSOR, 2)
        val rawStats = RawStats(blackLevel = blackLevel)
        rawReader.setOnImageAvailableListener({ r -> rawStats.consume(r) }, handler)

        var device: CameraDevice? = null
        var session: CameraCaptureSession? = null
        try {
            device = openCamera(manager, cameraId, handler)
            session = createSession(device, listOf(rawReader.surface), handler)
            val controller = ProbeController(
                session = session,
                device = device,
                handler = handler,
                characteristics = chars,
                targets = listOf(rawReader.surface),
                log = ::log,
            )

            log("=== saturation anchor: camera=$cameraId aperture=$aperture iso=$SAT_ISO ===")
            log("black=$blackLevel white=$whiteLevel fullRange=$fullRange")
            log("t_ms  raw_signal  implied_slope(DN/s)")

            val samples = mutableListOf<Pair<Long, Double>>()
            for (nanos in SAT_STEPS_NANOS) {
                rawStats.reset()
                val applied = controller.hold(null, SAT_ISO, nanos, frames = 3)
                Thread.sleep(200)
                val signal = rawStats.greenSignal()
                samples += applied.exposureNanos to signal
                log(
                    "%s  %s  %s".format(
                        fmtMs(applied.exposureNanos),
                        fmt(signal),
                        if (signal.isFinite() && applied.exposureNanos > 0) {
                            "%.0f".format(signal / (applied.exposureNanos / 1e9))
                        } else {
                            "n/a"
                        },
                    ),
                )
            }

            // Only well-above-black, well-below-clipping points live on the linear section.
            val usable = samples
                .filter {
                    it.second.isFinite() && it.second > fullRange * 0.01 && it.second < fullRange * 0.55
                }
                .sortedBy { it.first }
            log("usable linear points: ${usable.size}")
            if (usable.size < 2) {
                log("saturationAnchor: not enough usable points; change the light level and retry")
            } else {
                val pairwise = mutableListOf<Double>()
                for (i in usable.indices) {
                    for (j in i + 1 until usable.size) {
                        val dt = (usable[j].first - usable[i].first) / 1e9
                        if (dt > 0) pairwise += (usable[j].second - usable[i].second) / dt
                    }
                }
                val slope = pairwise.sorted()[pairwise.size / 2] // Theil-Sen, DN/s
                val tSatSeconds = fullRange / slope
                val evSat = log2(SAT_EV_CONSTANT * aperture * aperture / (SAT_ISO * tSatSeconds))
                val evSos = evSat - log2(SAT_TO_SOS_RATIO)

                log("raw slope (Theil-Sen) = %.0f DN/s".format(slope))
                log("t_sat (extrapolated)  = %s ms".format(fmtMs((tSatSeconds * 1e9).toLong())))
                log("EV100 if ISO is S_sat = %.3f".format(evSat))
                log("EV100 if ISO is SOS   = %.3f  (-%.2f stop)".format(evSos, log2(SAT_TO_SOS_RATIO)))

                val evAe = readAeEv(controller, aperture)
                if (evAe != null) {
                    log("EV100 from AE triangle = %.3f".format(evAe))
                    log("  AE - S_sat = %+.3f stops".format(evAe - evSat))
                    log("  AE - SOS   = %+.3f stops".format(evAe - evSos))
                } else {
                    log("EV100 from AE triangle = n/a")
                }
            }
        } catch (t: Throwable) {
            log("saturationAnchor=FAILED ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            runCatching { session?.close() }
            runCatching { device?.close() }
            runCatching { rawReader.close() }
            thread.quitSafely()
        }

        writeReport(context)
    }

    /**
     * Quantum shot-noise radiometry probe (ISO-free, zero external calibration).
     *
     * Measures real photoelectrons per pixel N_e in two completely independent ways:
     *   1. Single-frame Camera2 CaptureResult.SENSOR_NOISE_PROFILE (S = 1 / N_full).
     *   2. Two-frame identical manual RAW temporal difference (Var(I2 - I1) / 2 = g * mu + V_read),
     *      plus lag-1 spatial autocorrelation rho1 to detect hidden OEM RAW spatial denoising.
     *
     * Converts N_e directly into scene luminance and EV100 using only physical pixel area
     * (SENSOR_INFO_PHYSICAL_SIZE / rawSize), lens aperture, exposure time, and universal silicon
     * BSI green responsivity (kappa_Si ~ 2500 e-/(lux*s*um^2)). Android's ISO number does NOT
     * appear anywhere in the equation.
     */
    @Test
    fun shotNoiseAnchorProbe() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val cameraId = chooseCamera(manager)
        val chars = manager.getCameraCharacteristics(cameraId)
        val rawSizes = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.RAW_SENSOR)
            ?.toList()
            .orEmpty()
        if (rawSizes.isEmpty()) {
            log("shotNoiseAnchor: no RAW_SENSOR support")
            writeReport(context)
            return
        }

        val size = rawSizes.first()
        val aperture = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)
            ?.firstOrNull()?.toDouble() ?: 1.6
        val physSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val pixelArray = chars.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
        val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val cfa = chars.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)
            ?: CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB
        val whiteLevel = (chars.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 1023).toDouble()
        val staticBlackPattern = chars.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)
        val staticBlacks = if (staticBlackPattern != null) {
            doubleArrayOf(
                staticBlackPattern.getOffsetForIndex(0, 0).toDouble(),
                staticBlackPattern.getOffsetForIndex(1, 0).toDouble(),
                staticBlackPattern.getOffsetForIndex(0, 1).toDouble(),
                staticBlackPattern.getOffsetForIndex(1, 1).toDouble(),
            )
        } else {
            DoubleArray(4) { 64.0 }
        }
        val sensitivityRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val minIso = sensitivityRange?.lower?.coerceAtLeast(1) ?: 100
        val maxAnalogIso = (chars.get(CameraCharacteristics.SENSOR_MAX_ANALOG_SENSITIVITY) ?: minIso)
            .coerceAtLeast(minIso)
        val exposureRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val minExpNanos = exposureRange?.lower ?: 100_000L
        val maxExpNanos = exposureRange?.upper ?: 1_000_000_000L

        log("=== shot-noise anchor probe camera=$cameraId build=${Build.DISPLAY} ===")
        log("aperture=f/$aperture rawSize=${size.width}x${size.height} cfa=$cfa whiteLevel=$whiteLevel")
        log("physSizeMm=$physSize pixelArray=$pixelArray activeArray=$activeArray")
        log("sensitivityRange=$sensitivityRange maxAnalogIso=$maxAnalogIso expRange=$exposureRange")
        log("staticBlacks=${staticBlacks.joinToString(",") { "%.1f".format(it) }}")

        if (physSize == null || physSize.width <= 0f || physSize.height <= 0f) {
            log("shotNoiseAnchor: missing SENSOR_INFO_PHYSICAL_SIZE")
            writeReport(context)
            return
        }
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
            (size.width.toDouble() * size.height.toDouble())
        log(
            "effectivePhysMm=%.3fx%.3f effectivePixelArea=%.3f um^2 (pitch=%.2f um)".format(
                activePhysW,
                activePhysH,
                pixelAreaUm2,
                kotlin.math.sqrt(pixelAreaUm2),
            ),
        )

        val (yuvWidth, yuvHeight) = pickYuvSize(manager, cameraId)
        val thread = HandlerThread("GuangXiaShotNoise").apply { start() }
        val handler = Handler(thread.looper)
        val rawReader = ImageReader.newInstance(size.width, size.height, ImageFormat.RAW_SENSOR, 4)
        val yuvReader = ImageReader.newInstance(yuvWidth, yuvHeight, ImageFormat.YUV_420_888, 3)
        val patchCollector = RawPatchCollector(PATCH_SIZE)
        rawReader.setOnImageAvailableListener({ r -> patchCollector.consume(r) }, handler)
        yuvReader.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.close() }, handler)

        var device: CameraDevice? = null
        var session: CameraCaptureSession? = null
        try {
            device = openCamera(manager, cameraId, handler)
            session = createSession(device, listOf(rawReader.surface, yuvReader.surface), handler)
            val controller = ProbeController(
                session = session,
                device = device,
                handler = handler,
                characteristics = chars,
                targets = listOf(rawReader.surface, yuvReader.surface),
                log = ::log,
            )

            // Test at base analog ISO and (if available) a higher analog ISO to verify ISO invariance.
            val probeIsos = buildList {
                add(minIso)
                val secondIso = (minIso * 8).coerceAtMost(maxAnalogIso)
                if (secondIso > minIso) add(secondIso)
            }

            for (iso in probeIsos) {
                log("--- shot-noise run iso=$iso ---")
                // 1. Dark pair at minimum exposure to measure read-noise floor V_read.
                val darkApplied = controller.holdRaw(iso, minExpNanos, frames = 2)
                val darkPair = patchCollector.capturePair(timeoutMillis = 3_000L)
                val darkBlacks = darkApplied.dynamicBlackLevels ?: staticBlacks
                val darkStats = darkPair?.let { (a, b) ->
                    analysePatchPair(a, b, PATCH_SIZE, whiteLevel, darkBlacks, cfa)
                }
                val vRead = darkStats?.variance ?: 0.0
                val vReadMad = darkStats?.varianceMad ?: 0.0
                log(
                    "dark t=%s ms: mu=%s DN V=%.3f V_mad=%.3f rho1=%s".format(
                        fmtMs(darkApplied.exposureNanos),
                        darkStats?.let { fmt(it.meanSignal) } ?: "n/a",
                        vRead,
                        vReadMad,
                        darkStats?.let { "%.3f".format(it.lag1Corr) } ?: "n/a",
                    ),
                )

                // 2. Auto-range to put RAW mean signal cleanly inside [5%, 35%] of full scale.
                var expNanos = 30_000_000L.coerceIn(minExpNanos, maxExpNanos)
                var rangedStats: PatchPairStats? = null
                var rangedApplied = darkApplied
                repeat(4) { attempt ->
                    rangedApplied = controller.holdRaw(iso, expNanos, frames = 2)
                    val pair = patchCollector.capturePair(timeoutMillis = max(4_000L, expNanos / 1_000_000L * 4 + 2_000L))
                    val blacks = rangedApplied.dynamicBlackLevels ?: staticBlacks
                    rangedStats = pair?.let { (a, b) ->
                        analysePatchPair(a, b, PATCH_SIZE, whiteLevel, blacks, cfa)
                    }
                    val norm = rangedStats?.normalizedSignal ?: Double.NaN
                    log(
                        "auto-range #%d t=%s ms -> mu=%s DN norm=%s sat=%.3f".format(
                            attempt + 1,
                            fmtMs(rangedApplied.exposureNanos),
                            rangedStats?.let { fmt(it.meanSignal) } ?: "n/a",
                            if (norm.isFinite()) "%.4f".format(norm) else "n/a",
                            rangedStats?.saturatedFraction ?: 0.0,
                        ),
                    )
                    if (norm.isFinite() && norm in 0.05..0.38 && (rangedStats?.saturatedFraction ?: 1.0) < 0.01) {
                        return@repeat
                    }
                    val targetNorm = 0.16
                    val scale = when {
                        !norm.isFinite() || norm <= 0.002 -> 8.0
                        norm > 0.38 -> (targetNorm / norm).coerceIn(0.125, 0.5)
                        else -> (targetNorm / norm).coerceIn(2.0, 12.0)
                    }
                    expNanos = (expNanos * scale).toLong()
                        .coerceIn(minExpNanos, minOf(maxExpNanos, SHOT_NOISE_MAX_EXP_NANOS))
                }

                val s1 = rangedStats
                val a1 = rangedApplied
                if (s1 == null || !s1.meanSignal.isFinite() || s1.meanSignal <= 2.0) {
                    log("iso=$iso: insufficient RAW signal for PTC (mu=${s1?.meanSignal})")
                    continue
                }

                // 3. Second exposure at 2x (or 0.5x if near ceiling) for slope-based PTC gain g = dV/dmu.
                val t2Target = if (a1.exposureNanos * 2 <= minOf(maxExpNanos, SHOT_NOISE_MAX_EXP_NANOS) && s1.normalizedSignal < 0.25) {
                    a1.exposureNanos * 2
                } else {
                    (a1.exposureNanos / 2).coerceAtLeast(minExpNanos)
                }
                val a2 = controller.holdRaw(iso, t2Target, frames = 2)
                val pair2 = patchCollector.capturePair(timeoutMillis = max(4_000L, t2Target / 1_000_000L * 4 + 2_000L))
                val blacks2 = a2.dynamicBlackLevels ?: staticBlacks
                val s2 = pair2?.let { (a, b) ->
                    analysePatchPair(a, b, PATCH_SIZE, whiteLevel, blacks2, cfa)
                }

                log(
                    "pt1 t=%s ms mu=%.2f DN norm=%.4f V=%.3f V_mad=%.3f rho1=%.3f dynBlack=%s".format(
                        fmtMs(a1.exposureNanos),
                        s1.meanSignal,
                        s1.normalizedSignal,
                        s1.variance,
                        s1.varianceMad,
                        s1.lag1Corr,
                        a1.dynamicBlackLevels?.joinToString(",") { "%.1f".format(it) } ?: "null",
                    ),
                )
                if (s2 != null) {
                    log(
                        "pt2 t=%s ms mu=%.2f DN norm=%.4f V=%.3f V_mad=%.3f rho1=%.3f".format(
                            fmtMs(a2.exposureNanos),
                            s2.meanSignal,
                            s2.normalizedSignal,
                            s2.variance,
                            s2.varianceMad,
                            s2.lag1Corr,
                        ),
                    )
                }

                // --- Channel A: Direct Camera2 SENSOR_NOISE_PROFILE ---
                val np = a1.noiseProfile
                if (np != null && np.size >= 4) {
                    log(
                        "SENSOR_NOISE_PROFILE = %s".format(
                            np.joinToString(" | ") { "(S=%.3e, O=%.3e)".format(it.first, it.second) },
                        ),
                    )
                    val (g1Idx, g2Idx) = greenChannelIndices(cfa)
                    val sGreen = (np[g1Idx].first + np[g2Idx].first) * 0.5
                    if (sGreen > 0.0 && sGreen.isFinite()) {
                        val nFullHal = 1.0 / sGreen
                        val neHal = s1.normalizedSignal / sGreen
                        val ev100Hal = ev100FromElectrons(neHal, aperture, a1.exposureNanos / 1e9, pixelAreaUm2)
                        val trueIsoHal = truePhysicalIsoSat(nFullHal, pixelAreaUm2)
                        log(
                            "[HAL NOISE_PROFILE] N_full=%.0f e-  g=%.5f DN/e-  N_e=%.1f e-  trueIsoSat=%.1f (reported=%d)".format(
                                nFullHal,
                                sGreen * s1.fullRange,
                                neHal,
                                trueIsoHal,
                                a1.iso,
                            ),
                        )
                        log(
                            "[HAL NOISE_PROFILE] EV100=%.3f  EV@ISO400=%.3f".format(
                                ev100Hal,
                                ev100Hal + 2.0,
                            ),
                        )
                    }
                } else {
                    log("SENSOR_NOISE_PROFILE = null")
                }

                // --- Channel B: Two-frame RAW temporal difference PTC ---
                val gDarkSub = (s1.variance - vRead) / s1.meanSignal
                val gMadDarkSub = (s1.varianceMad - vReadMad) / s1.meanSignal
                val gSlope = if (s2 != null && kotlin.math.abs(s2.meanSignal - s1.meanSignal) > 5.0) {
                    (s2.variance - s1.variance) / (s2.meanSignal - s1.meanSignal)
                } else {
                    Double.NaN
                }
                val gSlopeMad = if (s2 != null && kotlin.math.abs(s2.meanSignal - s1.meanSignal) > 5.0) {
                    (s2.varianceMad - s1.varianceMad) / (s2.meanSignal - s1.meanSignal)
                } else {
                    Double.NaN
                }

                fun reportPtc(label: String, g: Double) {
                    if (!g.isFinite() || g <= 0.0) {
                        log("[$label] invalid gain g=$g")
                        return
                    }
                    val nFull = s1.fullRange / g
                    val ne = s1.meanSignal / g
                    val ev100 = ev100FromElectrons(ne, aperture, a1.exposureNanos / 1e9, pixelAreaUm2)
                    val trueIso = truePhysicalIsoSat(nFull, pixelAreaUm2)
                    log(
                        "[$label] g=%.5f DN/e-  N_full=%.0f e-  N_e=%.1f e-  trueIsoSat=%.1f  EV100=%.3f  EV@ISO400=%.3f".format(
                            g,
                            nFull,
                            ne,
                            trueIso,
                            ev100,
                            ev100 + 2.0,
                        ),
                    )
                }

                reportPtc("PTC dark-sub var", gDarkSub)
                reportPtc("PTC dark-sub MAD", gMadDarkSub)
                reportPtc("PTC 2-pt slope  ", gSlope)
                reportPtc("PTC 2-pt MAD    ", gSlopeMad)

                // --- Reference C: Old D1 Saturation Anchor (using nominal reported ISO) ---
                val tSatNominal = (a1.exposureNanos / 1e9) / s1.normalizedSignal
                val evD1 = log2(SAT_EV_CONSTANT * aperture * aperture / (a1.iso * tSatNominal))
                log("[OLD D1 nominal ISO=%d] EV100=%.3f  EV@ISO400=%.3f".format(a1.iso, evD1, evD1 + 2.0))
            }

            // --- Reference D: System AE triangle in the same session ---
            val evAe = readAeEv(controller, aperture)
            if (evAe != null) {
                log("[SYSTEM AE] EV100=%.3f  EV@ISO400=%.3f".format(evAe, evAe + 2.0))
            } else {
                log("[SYSTEM AE] n/a")
            }
        } catch (t: Throwable) {
            log("shotNoiseAnchor=FAILED ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            runCatching { session?.close() }
            runCatching { device?.close() }
            runCatching { rawReader.close() }
            runCatching { yuvReader.close() }
            thread.quitSafely()
        }

        writeReport(context)
    }

    private fun greenChannelIndices(cfa: Int): Pair<Int, Int> = when (cfa) {
        CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG,
        CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG,
        -> 0 to 3
        else -> 1 to 2 // RGGB, BGGR
    }

    private fun ev100FromElectrons(
        electronsPerPixel: Double,
        aperture: Double,
        exposureSeconds: Double,
        pixelAreaUm2: Double,
    ): Double = log2(
        8.0 * aperture * aperture * electronsPerPixel /
            (SHOT_NOISE_LENS_Q * SHOT_NOISE_SILICON_KAPPA * pixelAreaUm2 * exposureSeconds),
    )

    private fun truePhysicalIsoSat(nFullElectrons: Double, pixelAreaUm2: Double): Double {
        val hSatLuxSec = nFullElectrons / (SHOT_NOISE_SILICON_KAPPA * pixelAreaUm2)
        return 78.0 / hSatLuxSec
    }

    private data class PatchPairStats(
        val meanSignal: Double,
        val normalizedSignal: Double,
        val fullRange: Double,
        val variance: Double,
        val varianceMad: Double,
        val lag1Corr: Double,
        val saturatedFraction: Double,
    )

    private fun analysePatchPair(
        patchA: IntArray,
        patchB: IntArray,
        patchSize: Int,
        whiteLevel: Double,
        blacks: DoubleArray,
        cfa: Int,
    ): PatchPairStats {
        val (g1Idx, g2Idx) = greenChannelIndices(cfa)
        val g1x = g1Idx % 2
        val g1y = g1Idx / 2
        val g2x = g2Idx % 2
        val g2y = g2Idx / 2
        val quads = patchSize / 2
        val satThresh = whiteLevel * 0.98

        fun statsForSubChannel(dx: Int, dy: Int, black: Double): Triple<Double, Triple<Double, Double, Double>, Double> {
            val n = quads * quads
            val diffs = DoubleArray(n)
            var sumSig = 0.0
            var sumDiff = 0.0
            var sat = 0
            var k = 0
            for (qy in 0 until quads) {
                val rowBase = (qy * 2 + dy) * patchSize
                for (qx in 0 until quads) {
                    val idx = rowBase + (qx * 2 + dx)
                    val a = patchA[idx].toDouble()
                    val b = patchB[idx].toDouble()
                    sumSig += (a + b) * 0.5 - black
                    val d = b - a
                    diffs[k++] = d
                    sumDiff += d
                    if (a >= satThresh || b >= satThresh) sat++
                }
            }
            val meanSig = sumSig / n
            val meanDiff = sumDiff / n
            var sumSq = 0.0
            for (i in 0 until n) {
                val z = diffs[i] - meanDiff
                sumSq += z * z
            }
            val variance = sumSq / (2.0 * (n - 1).coerceAtLeast(1))

            // Robust MAD-based variance (immune to single-pixel motion/hot-pixel outliers).
            val absDevs = DoubleArray(n) { kotlin.math.abs(diffs[it] - meanDiff) }
            absDevs.sort()
            val mad = absDevs[n / 2]
            val sigmaMad = (mad / 0.67448975) / kotlin.math.sqrt(2.0)
            val varianceMad = sigmaMad * sigmaMad

            // Lag-1 horizontal autocorrelation on same green sub-channel (detects spatial RAW denoising).
            var cov = 0.0
            var den = 0.0
            for (qy in 0 until quads) {
                val base = qy * quads
                for (qx in 0 until quads - 1) {
                    val z0 = diffs[base + qx] - meanDiff
                    val z1 = diffs[base + qx + 1] - meanDiff
                    cov += z0 * z1
                    den += z0 * z0
                }
            }
            val rho1 = if (den > 1e-9) cov / den else 0.0
            return Triple(meanSig, Triple(variance, varianceMad, rho1), sat.toDouble() / n)
        }

        val (mu1, v1, sat1) = statsForSubChannel(g1x, g1y, blacks[g1Idx])
        val (mu2, v2, sat2) = statsForSubChannel(g2x, g2y, blacks[g2Idx])
        val meanGreenBlack = (blacks[g1Idx] + blacks[g2Idx]) * 0.5
        val fullRange = (whiteLevel - meanGreenBlack).coerceAtLeast(1.0)
        val meanSignal = (mu1 + mu2) * 0.5
        return PatchPairStats(
            meanSignal = meanSignal,
            normalizedSignal = meanSignal / fullRange,
            fullRange = fullRange,
            variance = (v1.first + v2.first) * 0.5,
            varianceMad = (v1.second + v2.second) * 0.5,
            lag1Corr = (v1.third + v2.third) * 0.5,
            saturatedFraction = (sat1 + sat2) * 0.5,
        )
    }

    /** Switches to ordinary auto exposure and reports the EV the current app would compute. */
    private fun readAeEv(controller: ProbeController, aperture: Double): Double? {
        val latest = java.util.concurrent.atomic.AtomicReference<Double>()
        controller.holdAe { result ->
            val t = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return@holdAe
            val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: return@holdAe
            if (t <= 0 || iso <= 0) return@holdAe
            val boost = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                result.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST)
            } else {
                null
            }
            latest.set(
                log2(aperture * aperture * 100.0 / ((t / 1e9) * effectiveSensitivity(iso, boost))),
            )
        }
        Thread.sleep(AE_SETTLE_MILLIS)
        return latest.get()
    }

    // ---------------------------------------------------------------- reporting

    private fun writeReport(context: Context) {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        val file = File(dir, "metering-probe.txt")
        runCatching { file.writeText(logBuffer.toString()) }
        Log.i(TAG, "report written to ${file.absolutePath}")
    }

    // ---------------------------------------------------------------- camera plumbing

    private fun chooseCamera(manager: CameraManager): String {
        val candidates = manager.cameraIdList.filter { id ->
            val chars = manager.getCameraCharacteristics(id)
            val facing = chars.get(CameraCharacteristics.LENS_FACING)
            val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
            facing == CameraCharacteristics.LENS_FACING_BACK &&
                caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
        }
        check(candidates.isNotEmpty()) { "no back camera with MANUAL_SENSOR" }
        return candidates.minByOrNull { id ->
            manager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)
                ?.firstOrNull() ?: Float.MAX_VALUE
        } ?: candidates.first()
    }

    private fun pickYuvSize(manager: CameraManager, cameraId: String): Pair<Int, Int> {
        val sizes = manager.getCameraCharacteristics(cameraId)
            .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.YUV_420_888)
            ?.toList()
            .orEmpty()
        return sizes.firstOrNull { it.width == 640 && it.height == 480 }
            ?.let { it.width to it.height }
            ?: sizes.minByOrNull { it.width * it.height }?.let { it.width to it.height }
            ?: (640 to 480)
    }

    private fun openCamera(manager: CameraManager, cameraId: String, handler: Handler): CameraDevice {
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
        check(latch.await(10, TimeUnit.SECONDS)) { "timed out opening camera" }
        error?.let { throw it }
        return checkNotNull(opened)
    }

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
                error = IllegalStateException("session configure failed")
                latch.countDown()
            }
        }, handler)
        check(latch.await(10, TimeUnit.SECONDS)) { "timed out configuring session" }
        error?.let { throw it }
        return checkNotNull(session)
    }

    private fun dumpCharacteristics(manager: CameraManager, cameraId: String) {
        val chars = manager.getCameraCharacteristics(cameraId)
        log("--- characteristics $cameraId ---")
        log("lens.apertures=${chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.toList()}")
        log("lens.focalLengths=${chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList()}")
        log("hardwareLevel=${chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)}")
        log("capabilities=${chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toList()}")
        log("control.availableModes=${chars.get(CameraCharacteristics.CONTROL_AVAILABLE_MODES)?.toList()}")
        log("control.aeAvailableModes=${chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)?.toList()}")
        log("control.aeLockAvailable=${chars.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE)}")
        log("control.awbLockAvailable=${chars.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE)}")
        log("control.aeAntibandingModes=${chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES)?.toList()}")
        log("sensor.exposureTimeRange=${chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)}")
        log("sensor.sensitivityRange=${chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)}")
        log("sensor.maxAnalogSensitivity=${chars.get(CameraCharacteristics.SENSOR_MAX_ANALOG_SENSITIVITY)}")
        log("sensor.maxFrameDuration=${chars.get(CameraCharacteristics.SENSOR_INFO_MAX_FRAME_DURATION)}")
        log("sensor.whiteLevel=${chars.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL)}")
        log("tonemap.availableModes=${chars.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES)?.toList()}")
        log("noiseReduction.availableModes=${chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)?.toList()}")
        log("edge.availableModes=${chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)?.toList()}")
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        log("scaler.rawSizes=${map?.getOutputSizes(ImageFormat.RAW_SENSOR)?.toList()}")
    }

    // ---------------------------------------------------------------- measurement

    private class ProbeController(
        private val session: CameraCaptureSession,
        private val device: CameraDevice,
        private val handler: Handler,
        private val characteristics: CameraCharacteristics,
        private val targets: List<Surface>,
        private val log: (String) -> Unit,
    ) {
        private val sensitivityRange =
            characteristics.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        private val exposureRange =
            characteristics.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)

        fun probeExposureAxis(stats: LumaStats) {
            log("--- warm-up (iso=$BASE_ISO t=${fmtMs(WARMUP_NANOS)}) ---")
            hold(stats, BASE_ISO, WARMUP_NANOS, frames = 5)
            log("warm-up ${stats.snapshot()} plane=${stats.describePlane()}")

            for (iso in LADDER_ISOS) {
                log("--- exposure axis: iso=$iso, frameDuration=max(t, 33ms) ---")
                log("kind  iso  req_t_ms  applied_t_ms  applied_iso  applied_fd_ms  aeMode  boost  luma")
                for (nanos in EXPOSURE_STEPS_NANOS) {
                    val frames = when {
                        nanos <= 100_000_000L -> 6
                        nanos <= 1_000_000_000L -> 3
                        else -> 2
                    }
                    val applied = hold(stats, iso, nanos, frames)
                    log(
                        "exp   $iso  ${fmtMs(nanos)}  ${fmtMs(applied.exposureNanos)}  " +
                            "${applied.iso}  ${fmtMs(applied.frameDurationNanos)}  " +
                            "${applied.aeMode}  ${applied.postRawBoost}  ${stats.snapshot()}",
                    )
                    log("      frames: ${applied.frameTrace()}")
                    if (nanos >= 1_000_000_000L) drain(stats)
                }
            }
        }

        fun probeGainAxis(stats: LumaStats) {
            log("--- gain axis: t=${fmtMs(GAIN_EXPOSURE_NANOS)} ---")
            log("kind  req_iso  applied_iso  applied_t_ms  boost  luma")
            for (iso in ISO_STEPS) {
                if (sensitivityRange != null && (iso < sensitivityRange.lower || iso > sensitivityRange.upper)) {
                    log("iso   $iso  SKIPPED out of range $sensitivityRange")
                    continue
                }
                val applied = hold(stats, iso, GAIN_EXPOSURE_NANOS, frames = 6)
                log(
                    "iso   $iso  ${applied.iso}  ${fmtMs(applied.exposureNanos)}  " +
                        "${applied.postRawBoost}  ${stats.snapshot()}",
                )
                log("      frames: ${applied.frameTrace()}")
            }
        }

        /** A short step that leaves the pipeline out of any long-exposure backlog. */
        private fun drain(stats: LumaStats) {
            hold(stats, BASE_ISO, DRAIN_NANOS, frames = 3)
        }

        /**
         * Finds, at [BASE_ISO], the exposure that puts the metering region in the middle of
         * the tone curve. The gain-axis self check needs a signal far from both the black
         * level and saturation, otherwise compression hides any gain error.
         */
        fun findMidGrayExposure(stats: LumaStats, startNanos: Long): Long {
            var nanos = startNanos
            repeat(6) {
                hold(stats, BASE_ISO, nanos, frames = 3)
                val median = stats.median()
                log("      mid-probe t=${fmtMs(nanos)} median=${fmt(median)}")
                nanos = when {
                    median.isNaN() || median < MID_LOW -> (nanos * 4).coerceAtMost(maxExposure())
                    median > MID_HIGH -> (nanos / 4).coerceAtLeast(minExposure())
                    else -> return nanos
                }
            }
            return nanos
        }

        private fun minExposure(): Long = exposureRange?.lower ?: 100_000L
        private fun maxExposure(): Long = exposureRange?.upper ?: 1_000_000_000L

        /** Sets one manual operating point and waits for [frames] completed captures. */
        fun hold(stats: LumaStats?, iso: Int, exposureNanos: Long, frames: Int): Applied {
            val clamped = exposureRange?.let { exposureNanos.coerceIn(it.lower, it.upper) } ?: exposureNanos
            val frameDuration = max(clamped, MIN_FRAME_DURATION_NANOS)

            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                targets.forEach { addTarget(it) }
                set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                set(CaptureRequest.SENSOR_SENSITIVITY, iso)
                set(CaptureRequest.SENSOR_EXPOSURE_TIME, clamped)
                set(CaptureRequest.SENSOR_FRAME_DURATION, frameDuration)
                set(CaptureRequest.CONTROL_CAPTURE_INTENT, CameraMetadata.CONTROL_CAPTURE_INTENT_PREVIEW)
                if (characteristics.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true) {
                    set(CaptureRequest.CONTROL_AWB_LOCK, true)
                }
            }

            val applied = Applied()
            val wanted = frames + 1 // the first result after a change may still be the old request
            val latch = CountDownLatch(wanted)
            val callback = object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    s: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult,
                ) {
                    applied.record(result)
                    if (applied.attempts <= wanted) latch.countDown()
                }
            }
            stats?.reset()
            runCatching { session.setRepeatingRequest(builder.build(), callback, handler) }
                .onFailure { log("      WARNING setRepeatingRequest failed: ${it.message}") }

            val timeout = max(MIN_TIMEOUT_MILLIS, clamped / 1_000_000L * wanted + 4_000L)
            if (!latch.await(timeout, TimeUnit.MILLISECONDS)) {
                log("      WARNING step timed out after ${timeout}ms (t=${fmtMs(clamped)})")
            }
            Thread.sleep(SETTLE_MILLIS)
            return applied
        }

        /** Manual operating point with noise reduction and hot-pixel processing turned OFF for PTC. */
        fun holdRaw(iso: Int, exposureNanos: Long, frames: Int): Applied {
            val clamped = exposureRange?.let { exposureNanos.coerceIn(it.lower, it.upper) } ?: exposureNanos
            val frameDuration = max(clamped, MIN_FRAME_DURATION_NANOS)

            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                targets.forEach { addTarget(it) }
                set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                set(CaptureRequest.SENSOR_SENSITIVITY, iso)
                set(CaptureRequest.SENSOR_EXPOSURE_TIME, clamped)
                set(CaptureRequest.SENSOR_FRAME_DURATION, frameDuration)
                set(CaptureRequest.CONTROL_CAPTURE_INTENT, CameraMetadata.CONTROL_CAPTURE_INTENT_PREVIEW)
                set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_OFF)
                set(CaptureRequest.HOT_PIXEL_MODE, CameraMetadata.HOT_PIXEL_MODE_OFF)
                set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                    characteristics.get(CameraCharacteristics.CONTROL_POST_RAW_SENSITIVITY_BOOST_RANGE)?.contains(100) == true
                ) {
                    set(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST, 100)
                }
                if (characteristics.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true) {
                    set(CaptureRequest.CONTROL_AWB_LOCK, true)
                }
            }

            val applied = Applied()
            val wanted = frames + 1
            val latch = CountDownLatch(wanted)
            val callback = object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    s: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult,
                ) {
                    applied.record(result)
                    if (applied.attempts <= wanted) latch.countDown()
                }
            }
            runCatching { session.setRepeatingRequest(builder.build(), callback, handler) }
                .onFailure { log("      WARNING holdRaw setRepeatingRequest failed: ${it.message}") }

            val timeout = max(MIN_TIMEOUT_MILLIS, clamped / 1_000_000L * wanted + 4_000L)
            if (!latch.await(timeout, TimeUnit.MILLISECONDS)) {
                log("      WARNING holdRaw timed out after ${timeout}ms (t=${fmtMs(clamped)})")
            }
            Thread.sleep(SETTLE_MILLIS)
            return applied
        }

        /** Hands the session back to ordinary auto exposure and streams results to [onResult]. */
        fun holdAe(onResult: (TotalCaptureResult) -> Unit) {
            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                targets.forEach { addTarget(it) }
                set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            }
            val callback = object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    s: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult,
                ) {
                    onResult(result)
                }
            }
            runCatching { session.setRepeatingRequest(builder.build(), callback, handler) }
                .onFailure { log("      WARNING holdAe failed: ${it.message}") }
        }
    }

    private class Applied {
        var exposureNanos: Long = -1
        var iso: Int = -1
        var frameDurationNanos: Long = -1
        var aeMode: Int? = null
        var postRawBoost: Int? = null
        var dynamicBlackLevels: DoubleArray? = null
        var noiseProfile: Array<android.util.Pair<Double, Double>>? = null
        var attempts: Int = 0
            private set

        private val trace = mutableListOf<String>()

        fun record(result: TotalCaptureResult) {
            attempts += 1
            val exposure = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: -1L
            val sensitivity = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: -1
            val frame = result.get(CaptureResult.SENSOR_FRAME_DURATION) ?: -1L
            exposureNanos = exposure
            iso = sensitivity
            frameDurationNanos = frame
            aeMode = result.get(CaptureResult.CONTROL_AE_MODE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                postRawBoost = result.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST)
                result.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)?.let { bl ->
                    if (bl.size >= 4) {
                        dynamicBlackLevels = doubleArrayOf(
                            bl[0].toDouble(),
                            bl[1].toDouble(),
                            bl[2].toDouble(),
                            bl[3].toDouble(),
                        )
                    }
                }
            }
            result.get(CaptureResult.SENSOR_NOISE_PROFILE)?.let { np ->
                noiseProfile = np
            }
            if (trace.size < 6) {
                trace += "#$attempts t=${fmtMs(exposure)} iso=$sensitivity fd=${fmtMs(frame)}"
            }
        }

        fun frameTrace(): String = if (trace.isEmpty()) "(none)" else trace.joinToString(" | ")
    }

    /** Captures two consecutive RAW_SENSOR center patches (aligned to 2x2 Bayer boundaries). */
    private class RawPatchCollector(private val patchSize: Int) {
        private val lock = Any()
        private var armed = false
        private var skipFirst = true
        private var firstPatch: IntArray? = null
        private var secondPatch: IntArray? = null
        private var latch: CountDownLatch? = null

        fun capturePair(timeoutMillis: Long): Pair<IntArray, IntArray>? {
            val l = CountDownLatch(1)
            synchronized(lock) {
                firstPatch = null
                secondPatch = null
                skipFirst = true
                latch = l
                armed = true
            }
            val ok = l.await(timeoutMillis, TimeUnit.MILLISECONDS)
            synchronized(lock) {
                armed = false
                val a = firstPatch
                val b = secondPatch
                return if (ok && a != null && b != null) a to b else null
            }
        }

        fun consume(reader: ImageReader) {
            val image = reader.acquireLatestImage() ?: return
            try {
                val shouldCopy = synchronized(lock) {
                    if (!armed) {
                        false
                    } else if (skipFirst) {
                        skipFirst = false
                        false
                    } else {
                        true
                    }
                }
                if (!shouldCopy) return

                val plane = image.planes[0]
                val buffer = plane.buffer
                val stride = plane.rowStride
                val bpp = plane.pixelStride.coerceAtLeast(2)
                val startRow = ((image.height - patchSize) / 2).coerceAtLeast(0) and 1.inv()
                val startCol = ((image.width - patchSize) / 2).coerceAtLeast(0) and 1.inv()
                val patch = IntArray(patchSize * patchSize)
                var k = 0
                for (r in 0 until patchSize) {
                    val rowStart = (startRow + r) * stride
                    for (c in 0 until patchSize) {
                        val idx = rowStart + (startCol + c) * bpp
                        val lo = buffer.get(idx).toInt() and 0xFF
                        val hi = buffer.get(idx + 1).toInt() and 0xFF
                        patch[k++] = lo or (hi shl 8)
                    }
                }
                synchronized(lock) {
                    if (!armed) return
                    if (firstPatch == null) {
                        firstPatch = patch
                    } else if (secondPatch == null) {
                        secondPatch = patch
                        armed = false
                        latch?.countDown()
                    }
                }
            } finally {
                image.close()
            }
        }
    }

    /** Rolling luma statistics collected from the YUV analysis stream. */
    private class LumaStats {
        private val means = mutableListOf<Double>()
        private var saturated = 0L
        private var total = 0L
        private var planeDescription = "unknown"

        @Synchronized
        fun consume(reader: ImageReader) {
            val image = reader.acquireLatestImage() ?: return
            try {
                if (image.format != ImageFormat.YUV_420_888) return
                val plane = image.planes[0]
                val buffer = plane.buffer
                planeDescription = "rowStride=${plane.rowStride} pixelStride=${plane.pixelStride} " +
                    "buffer=${buffer.capacity()} crop=${image.cropRect}"
                val wide = plane.pixelStride >= 2
                val white = if (wide) 1023.0 else 255.0
                val saturatedLevel = (white * 0.98).toInt()

                val crop = image.cropRect
                val left = crop.left + crop.width() / 4
                val right = crop.right - crop.width() / 4
                val top = crop.top + crop.height() / 4
                val bottom = crop.bottom - crop.height() / 4
                var sum = 0L
                var count = 0L
                var sat = 0L
                var y = top
                while (y < bottom) {
                    val rowStart = y * plane.rowStride
                    var x = left
                    while (x < right) {
                        val index = rowStart + x * plane.pixelStride
                        if (index + plane.pixelStride <= buffer.capacity()) {
                            val value = if (wide) {
                                (buffer.get(index).toInt() and 0xFF) or
                                    ((buffer.get(index + 1).toInt() and 0xFF) shl 8)
                            } else {
                                buffer.get(index).toInt() and 0xFF
                            }
                            sum += value
                            if (value >= saturatedLevel) sat++
                            count++
                        }
                        x += 4
                    }
                    y += 4
                }
                if (count > 0) {
                    means += sum.toDouble() / count
                    saturated += sat
                    total += count
                }
            } finally {
                image.close()
            }
        }

        @Synchronized
        fun reset() {
            means.clear()
            saturated = 0
            total = 0
        }

        @Synchronized
        fun describePlane(): String = planeDescription

        @Synchronized
        fun median(): Double {
            if (means.isEmpty()) return Double.NaN
            return means.sorted()[means.size / 2]
        }

        @Synchronized
        fun snapshot(): String {
            if (means.isEmpty()) return "images=0"
            val sorted = means.sorted()
            val satFraction = if (total == 0L) 0.0 else saturated.toDouble() / total
            return "images=${means.size} min=${fmt(sorted.first())} med=${fmt(sorted[sorted.size / 2])} " +
                "max=${fmt(sorted.last())} sat=%.3f".format(satFraction)
        }
    }

    /**
     * Black-subtracted **green-channel** mean of the centre of the RAW frame.
     *
     * RAW is pre-ISP, so this is linear in scene luminance x exposure x gain: it is the one
     * channel on this device that the vendor tone curve cannot distort. It is therefore the
     * internal reference the YUV channel is compared against.
     */
    private class RawStats(private val blackLevel: Double = 64.0) {
        @Volatile var count = 0
            private set
        private val greenMeans = mutableListOf<Double>()
        private val means = mutableListOf<Double>()
        private var description = "unknown"

        @Synchronized
        fun consume(reader: ImageReader) {
            val image: Image = reader.acquireLatestImage() ?: return
            try {
                val plane = image.planes[0]
                val buffer = plane.buffer
                val stride = plane.rowStride
                val bytesPerPixel = plane.pixelStride.coerceAtLeast(1)
                description = "rowStride=$stride pixelStride=$bytesPerPixel ${image.width}x${image.height}"
                val isWide = bytesPerPixel >= 2

                fun at(col: Int, row: Int): Int {
                    val index = row * stride + col * bytesPerPixel
                    return if (isWide) {
                        (buffer.get(index).toInt() and 0xFF) or
                            ((buffer.get(index + 1).toInt() and 0xFF) shl 8)
                    } else {
                        buffer.get(index).toInt() and 0xFF
                    }
                }

                // Centre half of the frame, i.e. the same scene region as the YUV metering box.
                val rowStart = image.height / 4
                val rowEnd = image.height * 3 / 4
                val colStart = (image.width / 4) and 1.inv()
                val colEnd = image.width * 3 / 4

                var greenSum = 0L
                var greenCount = 0L
                var allSum = 0L
                var allCount = 0L
                var row = rowStart
                while (row < rowEnd) {
                    var col = colStart
                    while (col < colEnd) {
                        val value = at(col, row)
                        allSum += value
                        allCount++
                        // COLOR_FILTER_ARRANGEMENT is GBRG on this sensor: green is where
                        // (col + row) is even.
                        if ((col + row) % 2 == 0) {
                            greenSum += value
                            greenCount++
                        }
                        col += 7
                    }
                    row += 7
                }
                if (greenCount > 0) greenMeans += greenSum.toDouble() / greenCount
                if (allCount > 0) means += allSum.toDouble() / allCount
                count += 1
            } finally {
                image.close()
            }
        }

        @Synchronized
        fun reset() {
            greenMeans.clear()
            means.clear()
        }

        /** Median of the per-frame black-subtracted green means. */
        @Synchronized
        fun greenSignal(): Double {
            if (greenMeans.isEmpty()) return Double.NaN
            return greenMeans.sorted()[greenMeans.size / 2] - blackLevel
        }

        @Synchronized
        fun mean(): String = if (means.isEmpty()) "n/a" else "%.1f".format(means.average())

        @Synchronized
        fun describe(): String = description
    }

    private companion object {
        const val TAG = "GuangXiaProbe"
        const val BASE_ISO = 100
        const val MIN_FRAME_DURATION_NANOS = 33_333_333L
        const val MIN_TIMEOUT_MILLIS = 5_000L
        const val SETTLE_MILLIS = 150L
        const val WARMUP_NANOS = 10_000_000L
        const val DRAIN_NANOS = 10_000_000L
        const val GAIN_EXPOSURE_NANOS = 10_000_000L
        const val GAIN_BASE_NANOS = 600_000_000L
        const val MID_LOW = 60.0
        const val MID_HIGH = 190.0

        const val RAW_BLACK = 64.0
        const val RAW_WHITE = 1023.0
        const val RAW_GRAY_FRACTION = 0.18
        const val RAWYUV_ISO = 6400

        val RAWYUV_STEPS_NANOS = longArrayOf(
            1_000_000L,
            3_000_000L,
            10_000_000L,
            33_000_000L,
            100_000_000L,
        )

        const val ALS_WINDOW_MILLIS = 8_000L
        const val SENSOR_WINDOW_MILLIS = 4_000L

        // --- saturation anchor (D1) -------------------------------------------------------
        /** Highest analog ISO on most sensors; keeps the measurement out of the digital region. */
        const val SAT_ISO = 6400
        const val AE_SETTLE_MILLIS = 2_500L

        /** 8 * 4 * 78 / pi: the whole ISO 12232 + focal-plane-exposure constant folded together. */
        const val SAT_EV_CONSTANT = 794.5

        /** S_sat / S_sos for an 18% mid-gray placement; the two ISO conventions differ by this. */
        const val SAT_TO_SOS_RATIO = 1.40

        // --- shot-noise anchor (ISO-free quantum radiometry) ------------------------------
        const val PATCH_SIZE = 256
        const val SHOT_NOISE_MAX_EXP_NANOS = 1_500_000_000L
        /** ISO 2720 focal-plane optical factor q = (pi/4) * T * v * cos^4(theta). */
        const val SHOT_NOISE_LENS_Q = 0.65
        /** Universal modern BSI CMOS green-channel responsivity in e- / (lux * s * um^2). */
        const val SHOT_NOISE_SILICON_KAPPA = 2500.0

        val SAT_STEPS_NANOS = longArrayOf(
            100_000L,
            300_000L,
            1_000_000L,
            3_000_000L,
            10_000_000L,
            33_000_000L,
            100_000_000L,
        )
        const val FUSION_WINDOW_MILLIS = 20_000L
        const val FUSION_SAMPLE_MILLIS = 500L

        /** Incident-light meter constant: correct exposure at ISO 100 needs E = 2.5 * 2^EV lux. */
        const val INCIDENT_LUX_PER_EV100 = 2.5

        fun log2(value: Double): Double = kotlin.math.ln(value) / kotlin.math.ln(2.0)

        val EXPOSURE_STEPS_NANOS = longArrayOf(
            100_000L, // 1/10000
            300_000L,
            1_000_000L,
            3_000_000L,
            10_000_000L, // 1/100
            33_000_000L, // ~1/30
            100_000_000L,
            300_000_000L,
            1_000_000_000L,
        )

        val ISO_STEPS = intArrayOf(100, 200, 400, 800, 1600, 3200, 6400, 12800, 19200)

        /** ISO 6400 is the analog ceiling: a second ladder there still shows signal in a dim room. */
        val LADDER_ISOS = intArrayOf(BASE_ISO, 6400)

        fun fmt(value: Double): String = if (value.isNaN()) "n/a" else "%.2f".format(value)

        fun fmtMs(nanos: Long): String = when {
            nanos <= 0 -> "n/a"
            nanos < 1_000_000L -> "%.3f".format(nanos / 1_000_000.0)
            else -> "%.2f".format(nanos / 1_000_000.0)
        }
    }
}
