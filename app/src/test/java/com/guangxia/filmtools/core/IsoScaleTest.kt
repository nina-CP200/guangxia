package com.guangxia.filmtools.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IsoScaleTest {
    @Test
    fun `zero delta selects SOS with no residual`() {
        val selection = selectIsoScaleConvention(0.0)

        assertEquals(IsoScaleConvention.SOS, selection.convention)
        assertEquals(0.0, selection.residualStops, 1e-9)
    }

    @Test
    fun `half stop selects saturation convention`() {
        val selection = selectIsoScaleConvention(0.5)

        assertEquals(IsoScaleConvention.SATURATION, selection.convention)
        assertEquals(0.015, selection.residualStops, 0.001)
    }

    @Test
    fun `exact saturation correction leaves zero residual`() {
        val selection = selectIsoScaleConvention(IsoScaleConvention.SATURATION.correctionStops)

        assertEquals(IsoScaleConvention.SATURATION, selection.convention)
        assertEquals(0.0, selection.residualStops, 1e-9)
    }

    @Test
    fun `small positive delta stays on SOS`() {
        val selection = selectIsoScaleConvention(0.2)

        assertEquals(IsoScaleConvention.SOS, selection.convention)
        assertEquals(0.2, selection.residualStops, 1e-9)
    }

    @Test
    fun `negative delta stays on SOS`() {
        val selection = selectIsoScaleConvention(-0.5)

        assertEquals(IsoScaleConvention.SOS, selection.convention)
        assertEquals(-0.5, selection.residualStops, 1e-9)
    }

    @Test
    fun `incident lux converts to EV100`() {
        assertEquals(0.0, ambientLuxToEv100(2.5), 1e-9)
        assertEquals(15.0, ambientLuxToEv100(2.5 * 32768.0), 1e-9)
        assertTrue(ambientLuxToEv100(0.0).isNaN())
        assertTrue(ambientLuxToEv100(Double.NaN).isNaN())
    }

    @Test
    fun `gray card reflected EV is about a fifth of a stop above incident`() {
        val offset = targetReflectedEv100(10.0, GRAY_CARD_REFLECTANCE) - 10.0

        assertEquals(0.196, offset, 0.001)
    }

    @Test
    fun `white paper reflected EV is about two and a half stops above incident`() {
        val offset = targetReflectedEv100(10.0, WHITE_PAPER_REFLECTANCE) - 10.0

        assertEquals(2.436, offset, 0.001)
    }

    @Test
    fun `exif sensitivity type maps only single conventions`() {
        assertEquals(IsoScaleConvention.SOS, isoConventionFromSensitivityType(1))
        assertEquals(IsoScaleConvention.SATURATION, isoConventionFromSensitivityType(3))
        assertNull(isoConventionFromSensitivityType(0))
        assertNull(isoConventionFromSensitivityType(2))
        assertNull(isoConventionFromSensitivityType(4))
        assertNull(isoConventionFromSensitivityType(7))
    }
}
