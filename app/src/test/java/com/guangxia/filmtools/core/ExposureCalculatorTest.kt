package com.guangxia.filmtools.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExposureCalculatorTest {
    @Test fun `sunny sixteen is EV 15`() {
        assertEquals(15.0, ExposureCalculator.ev100(16.0, 1.0 / 125.0, 100), 0.05)
    }

    @Test fun `aperture priority returns one over 125`() {
        val result = ExposureCalculator.shutterFor(15.0, 16.0, 100)
        assertEquals("1/125", result.displayValue)
        assertTrue(kotlin.math.abs(result.deviationStops) < 0.05)
    }

    @Test fun `shutter priority returns f16`() {
        val result = ExposureCalculator.apertureFor(15.0, 1.0 / 125.0, 100)
        assertEquals("f/16", result.displayValue)
    }

    @Test fun `higher film iso shortens shutter`() {
        val iso100 = ExposureCalculator.shutterFor(10.0, 8.0, 100)
        val iso400 = ExposureCalculator.shutterFor(10.0, 8.0, 400)
        assertTrue(iso400.snappedValue < iso100.snappedValue)
    }

    @Test fun `display EV follows selected film ISO without changing scene EV100`() {
        assertEquals(10.0, ExposureCalculator.displayEv(10.0, 100), 0.0)
        assertEquals(12.0, ExposureCalculator.displayEv(10.0, 400), 0.0)
        assertEquals(9.0, ExposureCalculator.displayEv(10.0, 50), 0.0)
    }

    @Test fun `iso 400 one sixtieth at f1_4 displays EV7 and round trips`() {
        val sceneEv100 = ExposureCalculator.ev100(1.4, 1.0 / 60.0, 400)

        assertEquals(4.88, sceneEv100, 0.01)
        assertEquals(6.88, ExposureCalculator.displayEv(sceneEv100, 400), 0.01)
        assertEquals("1/60", ExposureCalculator.shutterFor(sceneEv100, 1.4, 400).displayValue)
        assertEquals("1/60", ExposureCalculator.shutterForDisplayEv(6.88, 1.4).displayValue)
        assertEquals("f/1.4", ExposureCalculator.apertureForDisplayEv(6.88, 1.0 / 60.0).displayValue)
    }

    @Test fun `shutter priority displays wider than f1 without fake deviation`() {
        val result = ExposureCalculator.apertureFor(1.1, 1.0 / 30.0, 400)

        assertEquals("f/0.53", result.displayValue)
        assertEquals(result.exactValue, result.snappedValue, 0.0)
        assertEquals(0.0, result.deviationStops, 0.0)
    }

    @Test fun `decimal slow shutters are not mislabeled as reciprocal fractions`() {
        assertEquals("0.8s", ExposureCalculator.formatShutter(0.8))
        assertEquals("0.6s", ExposureCalculator.formatShutter(0.6))
        assertEquals("0.4s", ExposureCalculator.formatShutter(0.4))
        assertEquals("1/2", ExposureCalculator.formatShutter(0.5))
        assertEquals("1/3", ExposureCalculator.formatShutter(1.0 / 3.0))
    }
}
