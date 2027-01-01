package com.guangxia.filmtools.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExposureInputTest {
    @Test
    fun `parses a reciprocal shutter`() {
        assertEquals(1.0 / 125.0, ExposureInput.parseShutterSeconds("1/125")!!, 1e-12)
    }

    @Test
    fun `parses decimals and the seconds suffix`() {
        assertEquals(0.5, ExposureInput.parseShutterSeconds("0.5")!!, 1e-12)
        assertEquals(2.0, ExposureInput.parseShutterSeconds("2s")!!, 1e-12)
    }

    @Test
    fun `rejects invalid shutters`() {
        assertNull(ExposureInput.parseShutterSeconds("1/0"))
        assertNull(ExposureInput.parseShutterSeconds("abc"))
        assertNull(ExposureInput.parseShutterSeconds("-1/125"))
        assertNull(ExposureInput.parseShutterSeconds(""))
    }

    @Test
    fun `parses aperture with and without the prefix`() {
        assertEquals(8.0, ExposureInput.parseAperture("8")!!, 1e-12)
        assertEquals(8.0, ExposureInput.parseAperture("f/8")!!, 1e-12)
        assertEquals(5.6, ExposureInput.parseAperture("F/5.6")!!, 1e-12)
    }

    @Test
    fun `rejects invalid apertures`() {
        assertNull(ExposureInput.parseAperture("0"))
        assertNull(ExposureInput.parseAperture("f/"))
    }

    @Test
    fun `parses positive iso only`() {
        assertEquals(400, ExposureInput.parseIso("400")!!)
        assertNull(ExposureInput.parseIso("0"))
        assertNull(ExposureInput.parseIso("abc"))
    }
}
