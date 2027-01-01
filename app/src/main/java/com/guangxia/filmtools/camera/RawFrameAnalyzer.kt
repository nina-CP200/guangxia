package com.guangxia.filmtools.camera

import android.hardware.camera2.CameraCharacteristics
import android.media.Image
import com.guangxia.filmtools.core.MeteringMode
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class SensorRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
}

internal data class RawRegionStats(
    val meanGreenSignal: Double,
    val normalizedSignal: Double,
    val saturatedFraction: Double,
    val darkFraction: Double,
    val sampleCount: Long,
    val fullRange: Double,
)

internal data class PatchPairStats(
    val meanSignal: Double,
    val normalizedSignal: Double,
    val fullRange: Double,
    val variance: Double,
    val lag1Corr: Double,
    val saturatedFraction: Double,
)

/**
 * Pure 16-bit little-endian Bayer RAW_SENSOR analysis utilities:
 *  - [displayPointToSensorRect] maps PreviewView (FILL_CENTER + rotation) into RAW sensor ROI.
 *  - [sampleRaw16Buffer] measures black-subtracted linear green mean for AVERAGE or CENTER spot.
 *  - [copyCenterPatch] & [analysePatchPair] compute two-frame temporal variance and lag-1 spatial
 *    autocorrelation for quantum shot-noise (PTC) characterization.
 */
internal object RawFrameAnalyzer {
    const val CFA_RGGB = CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB // 0
    const val CFA_GRBG = CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG // 1
    const val CFA_GBRG = CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG // 2
    const val CFA_BGGR = CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR // 3

    private const val TARGET_QUADS = 6_000.0
    private const val SATURATION_THRESHOLD_FRACTION = 0.98
    private const val DARK_MARGIN_DN = 1.0

    fun greenChannelIndices(cfa: Int): Pair<Int, Int> = when (cfa) {
        CFA_GRBG, CFA_GBRG -> 0 to 3 // (0,0) and (1,1)
        else -> 1 to 2 // RGGB, BGGR: (1,0) and (0,1)
    }

    fun displayPointToSensorRect(
        pointX: Float,
        pointY: Float,
        viewWidth: Int,
        viewHeight: Int,
        sensorWidth: Int,
        sensorHeight: Int,
        rotationDegrees: Int,
        mode: MeteringMode,
        spotFraction: Float = 0.15f,
    ): SensorRect {
        if (sensorWidth <= 0 || sensorHeight <= 0) return SensorRect(0, 0, 0, 0)
        val rot = ((rotationDegrees % 360) + 360) % 360
        val swapped = rot == 90 || rot == 270
        val rotatedW = (if (swapped) sensorHeight else sensorWidth).toDouble()
        val rotatedH = (if (swapped) sensorWidth else sensorHeight).toDouble()

        var visibleW = 1.0
        var visibleH = 1.0
        if (viewWidth > 0 && viewHeight > 0) {
            val viewAspect = viewWidth.toDouble() / viewHeight.toDouble()
            val sensorAspect = rotatedW / rotatedH
            if (viewAspect > sensorAspect) {
                visibleH = (sensorAspect / viewAspect).coerceIn(0.1, 1.0)
            } else if (viewAspect < sensorAspect) {
                visibleW = (viewAspect / sensorAspect).coerceIn(0.1, 1.0)
            }
        }

        val visLeft = 0.5 - visibleW * 0.5
        val visRight = 0.5 + visibleW * 0.5
        val visTop = 0.5 - visibleH * 0.5
        val visBottom = 0.5 + visibleH * 0.5

        val (rLeft, rTop, rRight, rBottom) = if (mode == MeteringMode.AVERAGE) {
            Quad(visLeft, visTop, visRight, visBottom)
        } else {
            val cx = visLeft + pointX.coerceIn(0f, 1f) * visibleW
            val cy = visTop + pointY.coerceIn(0f, 1f) * visibleH
            val halfW = visibleW * spotFraction * 0.5
            val halfH = visibleH * spotFraction * 0.5
            Quad(
                (cx - halfW).coerceIn(0.0, 1.0),
                (cy - halfH).coerceIn(0.0, 1.0),
                (cx + halfW).coerceIn(0.0, 1.0),
                (cy + halfH).coerceIn(0.0, 1.0),
            )
        }

        val corners = listOf(
            unrotatePoint(rLeft, rTop, rot),
            unrotatePoint(rRight, rTop, rot),
            unrotatePoint(rLeft, rBottom, rot),
            unrotatePoint(rRight, rBottom, rot),
        )
        val uMin = corners.minOf { it.first }.coerceIn(0.0, 1.0)
        val uMax = corners.maxOf { it.first }.coerceIn(0.0, 1.0)
        val vMin = corners.minOf { it.second }.coerceIn(0.0, 1.0)
        val vMax = corners.maxOf { it.second }.coerceIn(0.0, 1.0)

        val left = (uMin * sensorWidth).roundToInt().coerceIn(0, sensorWidth - 1)
        val top = (vMin * sensorHeight).roundToInt().coerceIn(0, sensorHeight - 1)
        val right = (uMax * sensorWidth).roundToInt().coerceIn(left + 1, sensorWidth)
        val bottom = (vMax * sensorHeight).roundToInt().coerceIn(top + 1, sensorHeight)
        return SensorRect(left, top, right, bottom)
    }

    private fun unrotatePoint(sx: Double, sy: Double, rotationDegrees: Int): Pair<Double, Double> =
        when (rotationDegrees) {
            90 -> sy to (1.0 - sx)
            180 -> (1.0 - sx) to (1.0 - sy)
            270 -> (1.0 - sy) to sx
            else -> sx to sy
        }

    private data class Quad(val l: Double, val t: Double, val r: Double, val b: Double)

    fun analyzeRawImage(
        image: Image,
        roi: SensorRect,
        whiteLevel: Double,
        blackLevels: DoubleArray,
        cfa: Int,
    ): RawRegionStats {
        val plane = image.planes[0]
        return sampleRaw16Buffer(
            buffer = plane.buffer,
            width = image.width,
            height = image.height,
            rowStride = plane.rowStride,
            pixelStride = plane.pixelStride.coerceAtLeast(2),
            roi = roi,
            whiteLevel = whiteLevel,
            blackLevels = blackLevels,
            cfa = cfa,
        )
    }

    fun sampleRaw16Buffer(
        buffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        roi: SensorRect,
        whiteLevel: Double,
        blackLevels: DoubleArray,
        cfa: Int,
    ): RawRegionStats {
        val safeBlack = if (blackLevels.size >= 4) blackLevels else DoubleArray(4) { 0.0 }
        val rLeft = roi.left.coerceIn(0, max(0, width - 2)) and 1.inv()
        val rTop = roi.top.coerceIn(0, max(0, height - 2)) and 1.inv()
        val rRight = min(width, max(rLeft + 2, roi.right)) and 1.inv()
        val rBottom = min(height, max(rTop + 2, roi.bottom)) and 1.inv()

        val quadsX = ((rRight - rLeft) / 2).coerceAtLeast(1)
        val quadsY = ((rBottom - rTop) / 2).coerceAtLeast(1)
        val quadStep = sqrt((quadsX.toDouble() * quadsY.toDouble()) / TARGET_QUADS)
            .roundToInt()
            .coerceAtLeast(1)
        val pixelStep = quadStep * 2

        val useGreenPair = cfa == CFA_RGGB || cfa == CFA_GRBG || cfa == CFA_GBRG || cfa == CFA_BGGR
        val (g1Idx, g2Idx) = greenChannelIndices(cfa)
        val g1x = g1Idx % 2
        val g1y = g1Idx / 2
        val g2x = g2Idx % 2
        val g2y = g2Idx / 2
        val g1Black = safeBlack[g1Idx]
        val g2Black = safeBlack[g2Idx]
        val meanGreenBlack = if (useGreenPair) (g1Black + g2Black) * 0.5 else safeBlack.average()
        val fullRange = (whiteLevel - meanGreenBlack).coerceAtLeast(1.0)
        val satThreshold = whiteLevel * SATURATION_THRESHOLD_FRACTION
        val cap = buffer.capacity()

        var signalSum = 0.0
        var count = 0L
        var satCount = 0L
        var darkCount = 0L

        var row = rTop
        while (row + 1 < rBottom) {
            val row0Start = row * rowStride
            val row1Start = (row + 1) * rowStride
            var col = rLeft
            while (col + 1 < rRight) {
                if (useGreenPair) {
                    val idx1 = (if (g1y == 0) row0Start else row1Start) + (col + g1x) * pixelStride
                    val idx2 = (if (g2y == 0) row0Start else row1Start) + (col + g2x) * pixelStride
                    if (idx1 + 1 < cap && idx2 + 1 < cap) {
                        val v1 = readUInt16LE(buffer, idx1)
                        val v2 = readUInt16LE(buffer, idx2)
                        signalSum += (v1 - g1Black) + (v2 - g2Black)
                        if (v1 >= satThreshold) satCount++
                        if (v2 >= satThreshold) satCount++
                        if (v1 <= g1Black + DARK_MARGIN_DN) darkCount++
                        if (v2 <= g2Black + DARK_MARGIN_DN) darkCount++
                        count += 2
                    }
                } else {
                    for (dy in 0..1) {
                        val rStart = if (dy == 0) row0Start else row1Start
                        for (dx in 0..1) {
                            val idx = rStart + (col + dx) * pixelStride
                            if (idx + 1 < cap) {
                                val v = readUInt16LE(buffer, idx)
                                val b = safeBlack[dy * 2 + dx]
                                signalSum += (v - b)
                                if (v >= satThreshold) satCount++
                                if (v <= b + DARK_MARGIN_DN) darkCount++
                                count++
                            }
                        }
                    }
                }
                col += pixelStep
            }
            row += pixelStep
        }

        if (count == 0L) {
            return RawRegionStats(Double.NaN, Double.NaN, 0.0, 1.0, 0L, fullRange)
        }
        val meanSignal = signalSum / count.toDouble()
        return RawRegionStats(
            meanGreenSignal = meanSignal,
            normalizedSignal = meanSignal / fullRange,
            saturatedFraction = satCount.toDouble() / count.toDouble(),
            darkFraction = darkCount.toDouble() / count.toDouble(),
            sampleCount = count,
            fullRange = fullRange,
        )
    }

    /** Copies a Bayer-aligned [patchSize]x[patchSize] center crop from a 16-bit RAW_SENSOR image. */
    fun copyCenterPatch(image: Image, patchSize: Int): IntArray {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val stride = plane.rowStride
        val bpp = plane.pixelStride.coerceAtLeast(2)
        val size = min(patchSize, min(image.width, image.height)) and 1.inv()
        val startRow = ((image.height - size) / 2).coerceAtLeast(0) and 1.inv()
        val startCol = ((image.width - size) / 2).coerceAtLeast(0) and 1.inv()
        val patch = IntArray(size * size)
        var k = 0
        for (r in 0 until size) {
            val rowStart = (startRow + r) * stride
            for (c in 0 until size) {
                val idx = rowStart + (startCol + c) * bpp
                patch[k++] = readUInt16LE(buffer, idx)
            }
        }
        return patch
    }

    /**
     * Computes black-subtracted green mean, single-frame temporal variance `Var(B - A) / 2`,
     * and lag-1 same-channel spatial autocorrelation `rho1` from two consecutive RAW patches.
     */
    fun analysePatchPair(
        patchA: IntArray,
        patchB: IntArray,
        patchSize: Int,
        whiteLevel: Double,
        blacks: DoubleArray,
        cfa: Int,
    ): PatchPairStats {
        val safeBlacks = if (blacks.size >= 4) blacks else DoubleArray(4) { 0.0 }
        val (g1Idx, g2Idx) = greenChannelIndices(cfa)
        val g1x = g1Idx % 2
        val g1y = g1Idx / 2
        val g2x = g2Idx % 2
        val g2y = g2Idx / 2
        val quads = patchSize / 2
        val satThresh = whiteLevel * SATURATION_THRESHOLD_FRACTION

        fun statsForSubChannel(dx: Int, dy: Int, black: Double): SubStats {
            val n = quads * quads
            if (n < 4) return SubStats(Double.NaN, Double.NaN, 0.0, 1.0)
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
            return SubStats(meanSig, variance, rho1, sat.toDouble() / n)
        }

        val s1 = statsForSubChannel(g1x, g1y, safeBlacks[g1Idx])
        val s2 = statsForSubChannel(g2x, g2y, safeBlacks[g2Idx])
        val meanGreenBlack = (safeBlacks[g1Idx] + safeBlacks[g2Idx]) * 0.5
        val fullRange = (whiteLevel - meanGreenBlack).coerceAtLeast(1.0)
        val meanSignal = (s1.mean + s2.mean) * 0.5
        return PatchPairStats(
            meanSignal = meanSignal,
            normalizedSignal = meanSignal / fullRange,
            fullRange = fullRange,
            variance = (s1.variance + s2.variance) * 0.5,
            lag1Corr = (s1.rho1 + s2.rho1) * 0.5,
            saturatedFraction = (s1.sat + s2.sat) * 0.5,
        )
    }

    private data class SubStats(
        val mean: Double,
        val variance: Double,
        val rho1: Double,
        val sat: Double,
    )

    private fun readUInt16LE(buffer: ByteBuffer, index: Int): Int {
        val lo = buffer.get(index).toInt() and 0xFF
        val hi = buffer.get(index + 1).toInt() and 0xFF
        return lo or (hi shl 8)
    }
}
