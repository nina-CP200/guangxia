package com.guangxia.filmtools.camera

import com.guangxia.filmtools.core.MeteringMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.random.Random

class RawFrameAnalyzerTest {
    private fun createSyntheticBayerBuffer(
        width: Int,
        height: Int,
        quadValues: IntArray, // [0]=(0,0), [1]=(1,0), [2]=(0,1), [3]=(1,1)
    ): ByteBuffer {
        val buf = ByteBuffer.allocate(width * height * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val idx = (y and 1) * 2 + (x and 1)
                val v = quadValues[idx]
                buf.put((v and 0xFF).toByte())
                buf.put(((v ushr 8) and 0xFF).toByte())
            }
        }
        buf.rewind()
        return buf
    }

    @Test fun `sampleRaw16Buffer selects exact green channels for all 4 Bayer CFAs`() {
        val width = 64
        val height = 64
        val roi = SensorRect(0, 0, width, height)
        val blacks = doubleArrayOf(64.0, 64.0, 64.0, 64.0)

        // RGGB & BGGR have greens at indices 1 (1,0) and 2 (0,1).
        val rggbBuf = createSyntheticBayerBuffer(width, height, intArrayOf(900, 264, 264, 500))
        val rggbStats = RawFrameAnalyzer.sampleRaw16Buffer(
            rggbBuf, width, height, width * 2, 2, roi, whiteLevel = 1023.0, blacks, RawFrameAnalyzer.CFA_RGGB,
        )
        assertEquals(200.0, rggbStats.meanGreenSignal, 1e-6)
        assertEquals(200.0 / 959.0, rggbStats.normalizedSignal, 1e-6)

        val bggrStats = RawFrameAnalyzer.sampleRaw16Buffer(
            rggbBuf, width, height, width * 2, 2, roi, whiteLevel = 1023.0, blacks, RawFrameAnalyzer.CFA_BGGR,
        )
        assertEquals(200.0, bggrStats.meanGreenSignal, 1e-6)

        // GBRG & GRBG have greens at indices 0 (0,0) and 3 (1,1).
        val gbrgBuf = createSyntheticBayerBuffer(width, height, intArrayOf(314, 900, 500, 314))
        val gbrgStats = RawFrameAnalyzer.sampleRaw16Buffer(
            gbrgBuf, width, height, width * 2, 2, roi, whiteLevel = 1023.0, blacks, RawFrameAnalyzer.CFA_GBRG,
        )
        assertEquals(250.0, gbrgStats.meanGreenSignal, 1e-6)

        val grbgStats = RawFrameAnalyzer.sampleRaw16Buffer(
            gbrgBuf, width, height, width * 2, 2, roi, whiteLevel = 1023.0, blacks, RawFrameAnalyzer.CFA_GRBG,
        )
        assertEquals(250.0, grbgStats.meanGreenSignal, 1e-6)
    }

    @Test fun `analysePatchPair recovers true temporal variance and detects spatial smoothing`() {
        val patchSize = 128
        val blacks = doubleArrayOf(64.0, 64.0, 64.0, 64.0)
        val rng = Random(42)

        // Independent Gaussian-like temporal noise with sigma = 4.0 -> variance = 16.0, rho1 ~ 0.
        fun nextGaussian(r: Random): Double {
            // Irwin-Hall approximation (sum of 12 uniforms - 6): mean 0, var 1.
            var s = 0.0
            repeat(12) { s += r.nextDouble() }
            return s - 6.0
        }

        val patchA = IntArray(patchSize * patchSize)
        val patchB = IntArray(patchSize * patchSize)
        for (i in patchA.indices) {
            patchA[i] = (264.0 + 4.0 * nextGaussian(rng)).toInt().coerceIn(0, 1023)
            patchB[i] = (264.0 + 4.0 * nextGaussian(rng)).toInt().coerceIn(0, 1023)
        }

        val cleanStats = RawFrameAnalyzer.analysePatchPair(
            patchA, patchB, patchSize, whiteLevel = 1023.0, blacks, RawFrameAnalyzer.CFA_GBRG,
        )
        assertEquals(200.0, cleanStats.meanSignal, 2.0)
        assertEquals(16.0, cleanStats.variance, 2.0)
        assertTrue("Clean RAW rho1 should be near 0, got ${cleanStats.lag1Corr}", abs(cleanStats.lag1Corr) < 0.08)

        // Now apply a simple 2-tap horizontal same-channel box blur (cooked RAW): rho1 should jump > 0.35.
        val smoothA = IntArray(patchSize * patchSize)
        val smoothB = IntArray(patchSize * patchSize)
        for (y in 0 until patchSize) {
            for (x in 0 until patchSize) {
                val prevX = (x - 2).coerceAtLeast(x and 1)
                val idx = y * patchSize + x
                val prevIdx = y * patchSize + prevX
                smoothA[idx] = (patchA[idx] + patchA[prevIdx]) / 2
                smoothB[idx] = (patchB[idx] + patchB[prevIdx]) / 2
            }
        }
        val cookedStats = RawFrameAnalyzer.analysePatchPair(
            smoothA, smoothB, patchSize, whiteLevel = 1023.0, blacks, RawFrameAnalyzer.CFA_GBRG,
        )
        assertTrue("Smoothed RAW rho1 should exceed 0.35, got ${cookedStats.lag1Corr}", cookedStats.lag1Corr > 0.35)
    }

    @Test fun `displayPointToSensorRect maps FILL_CENTER portrait preview and spot ROI`() {
        // 4080x3072 landscape sensor rotated 90 deg for portrait 1080x1920 preview
        val avgRect = RawFrameAnalyzer.displayPointToSensorRect(
            pointX = 0.5f,
            pointY = 0.5f,
            viewWidth = 1080,
            viewHeight = 1920,
            sensorWidth = 4080,
            sensorHeight = 3072,
            rotationDegrees = 90,
            mode = MeteringMode.AVERAGE,
        )
        // Rotated sensor is 3072x4080 (aspect 0.753); view is 1080x1920 (aspect 0.5625) -> horizontal crop in portrait
        // which corresponds to vertical (Y) crop in unrotated sensor coordinates.
        assertEquals(4080, avgRect.width)
        assertTrue("Expected cropped sensor height < 3072, got ${avgRect.height}", avgRect.height in 2200..2400)

        val spotRect = RawFrameAnalyzer.displayPointToSensorRect(
            pointX = 0.5f,
            pointY = 0.5f,
            viewWidth = 1080,
            viewHeight = 1920,
            sensorWidth = 4080,
            sensorHeight = 3072,
            rotationDegrees = 90,
            mode = MeteringMode.CENTER,
            spotFraction = 0.15f,
        )
        assertEquals(4080 * 0.15, spotRect.width.toDouble(), 10.0)
        assertEquals(avgRect.height * 0.15, spotRect.height.toDouble(), 10.0)
    }

    @Test fun `MeterLogStore trimRingLines keeps only the latest 200 entries`() {
        val entries = (1..250).map { "entry-$it" }
        val trimmed = MeterLogStore.trimRingLines(entries, MeterLogStore.MAX_ENTRIES)
        assertEquals(200, trimmed.size)
        assertEquals("entry-51", trimmed.first())
        assertEquals("entry-250", trimmed.last())
    }
}
