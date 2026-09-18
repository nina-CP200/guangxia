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
                target = reader.surface,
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
                target = rawReader.surface,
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
                target = reader.surface,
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
        private val target: Surface,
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
                addTarget(target)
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
    }

    private class Applied {
        var exposureNanos: Long = -1
        var iso: Int = -1
        var frameDurationNanos: Long = -1
        var aeMode: Int? = null
        var postRawBoost: Int? = null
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
            }
            if (trace.size < 6) {
                trace += "#$attempts t=${fmtMs(exposure)} iso=$sensitivity fd=${fmtMs(frame)}"
            }
        }

        fun frameTrace(): String = if (trace.isEmpty()) "(none)" else trace.joinToString(" | ")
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

    private class RawStats {
        @Volatile var count = 0
            private set
        private val means = mutableListOf<Double>()
        private var description = "unknown"

        @Synchronized
        fun consume(reader: ImageReader) {
            val image: Image = reader.acquireLatestImage() ?: return
            try {
                val plane = image.planes[0]
                val buffer = plane.buffer
                description = "rowStride=${plane.rowStride} pixelStride=${plane.pixelStride}"
                val bytesPerPixel = plane.pixelStride.coerceAtLeast(1)
                val isWide = bytesPerPixel >= 2
                var sum = 0L
                var n = 0L
                var index = 0
                val step = 97 * bytesPerPixel
                while (index + bytesPerPixel <= buffer.capacity() && n < 20_000) {
                    val value = if (isWide) {
                        (buffer.get(index).toInt() and 0xFF) or
                            ((buffer.get(index + 1).toInt() and 0xFF) shl 8)
                    } else {
                        buffer.get(index).toInt() and 0xFF
                    }
                    sum += value
                    n++
                    index += step
                }
                if (n > 0) means += sum.toDouble() / n
                count += 1
            } finally {
                image.close()
            }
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
