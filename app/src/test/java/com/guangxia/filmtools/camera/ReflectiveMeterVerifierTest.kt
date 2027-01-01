package com.guangxia.filmtools.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class ReflectiveMeterVerifierTest {
    @Test
    fun threeContractSatisfyingFramesProduceAReading() {
        val verifier = verifier()

        assertTrue(verifier.accept(sample(ev100 = 10.0, y = 100.0)) is ReflectiveVerdict.Pending)
        assertTrue(verifier.accept(sample(ev100 = 10.0, y = 101.0)) is ReflectiveVerdict.Pending)

        val verdict = verifier.accept(sample(ev100 = 10.0, y = 102.0))
        assertTrue(verdict is ReflectiveVerdict.Complete)
        val reading = (verdict as ReflectiveVerdict.Complete).reading
        assertEquals("back", reading.cameraId)
        assertEquals(10.0, reading.sceneEv100, 0.01)
        assertEquals(100, reading.sensitivity)
        assertEquals(101.0, reading.aeTargetY, 0.001)
        assertTrue(reading.stabilitySpreadStops < 0.12)
    }

    @Test
    fun framesThatDidNotHonorTheRequestedSensitivityAreIgnored() {
        val verifier = verifier()

        repeat(6) { verifier.accept(sample(ev100 = 10.0, y = 100.0, iso = 400)) }

        assertEquals(0, verifier.stableSampleCount)
    }

    @Test
    fun framesWithoutTheSensitivityPriorityConfirmationAreIgnored() {
        val verifier = verifier()

        repeat(6) { verifier.accept(sample(ev100 = 10.0, y = 100.0, priorityMode = 0)) }
        repeat(6) { verifier.accept(sample(ev100 = 10.0, y = 100.0, priorityMode = null)) }

        assertEquals(0, verifier.stableSampleCount)
    }

    @Test
    fun unstableLumaKeepsTheVerifierWaitingUntilAStableWindowAppears() {
        val verifier = verifier()

        verifier.accept(sample(ev100 = 10.0, y = 100.0))
        verifier.accept(sample(ev100 = 10.0, y = 100.0))
        // One stop brighter: outside the 0.12 stop stability window.
        assertTrue(verifier.accept(sample(ev100 = 10.0, y = 200.0)) is ReflectiveVerdict.Pending)
        assertTrue(verifier.accept(sample(ev100 = 10.0, y = 101.0)) is ReflectiveVerdict.Pending)
        assertTrue(verifier.accept(sample(ev100 = 10.0, y = 102.0)) is ReflectiveVerdict.Pending)

        // The bright frame has now rolled out of the three-frame window.
        assertTrue(verifier.accept(sample(ev100 = 10.0, y = 103.0)) is ReflectiveVerdict.Complete)
    }

    @Test
    fun unstableExposureKeepsTheVerifierWaiting() {
        val verifier = verifier()

        verifier.accept(sample(ev100 = 9.0, y = 100.0))
        verifier.accept(sample(ev100 = 10.0, y = 100.0))
        assertTrue(verifier.accept(sample(ev100 = 11.0, y = 100.0)) is ReflectiveVerdict.Pending)
        assertTrue(verifier.accept(sample(ev100 = 10.0, y = 100.0)) is ReflectiveVerdict.Pending)
        assertTrue(verifier.accept(sample(ev100 = 10.0, y = 100.0)) is ReflectiveVerdict.Pending)

        assertTrue(verifier.accept(sample(ev100 = 10.0, y = 100.0)) is ReflectiveVerdict.Complete)
    }

    @Test
    fun aRaisedSensitivityBoostBreaksTheFixedIsoContract() {
        val verifier = verifier(postRawBoostMustBeFixed = true)

        repeat(6) { verifier.accept(sample(ev100 = 10.0, y = 100.0, postRawBoost = 200)) }

        assertEquals(0, verifier.stableSampleCount)
    }

    @Test
    fun aSensorWithoutTheBoostRangeStillVerifies() {
        val verifier = verifier(postRawBoostMustBeFixed = false)

        verifier.accept(sample(ev100 = 10.0, y = 100.0, postRawBoost = null))
        verifier.accept(sample(ev100 = 10.0, y = 100.0, postRawBoost = null))

        assertTrue(verifier.accept(sample(ev100 = 10.0, y = 100.0, postRawBoost = null)) is ReflectiveVerdict.Complete)
    }

    @Test
    fun darkFramesBelowTheNoiseFloorAreIgnored() {
        val verifier = verifier()

        repeat(6) { verifier.accept(sample(ev100 = 10.0, y = 2.0)) }

        assertEquals(0, verifier.stableSampleCount)
    }

    @Test
    fun resetDropsTheAccumulatedWindow() {
        val verifier = verifier()

        verifier.accept(sample(ev100 = 10.0, y = 100.0))
        verifier.accept(sample(ev100 = 10.0, y = 100.0))
        verifier.reset()
        assertEquals(0, verifier.stableSampleCount)

        assertTrue(verifier.accept(sample(ev100 = 10.0, y = 100.0)) is ReflectiveVerdict.Pending)
    }

    private fun verifier(postRawBoostMustBeFixed: Boolean = true) = ReflectiveMeterVerifier(
        cameraId = "back",
        requestedSensitivity = 100,
        postRawBoostMustBeFixed = postRawBoostMustBeFixed,
    )

    private fun sample(
        ev100: Double,
        y: Double,
        aperture: Double = 2.0,
        iso: Int = 100,
        postRawBoost: Int? = 100,
        aeState: Int? = null,
        priorityMode: Int? = AE_SENSITIVITY_PRIORITY,
    ) = ReflectiveSample(
        timestampNanos = 1_000_000_000L,
        aperture = aperture,
        exposureNanos = (aperture * aperture / 2.0.pow(ev100) * 1_000_000_000.0).toLong(),
        sensitivity = iso,
        postRawBoost = postRawBoost,
        aeState = aeState,
        aePriorityMode = priorityMode,
        averageY = y,
        timestampDeltaNanos = 1_000_000L,
    )
}
