package com.guangxia.filmtools.core

import kotlin.math.abs
import kotlin.math.ln

/**
 * ISO 12232:2006 defines more than one arithmetic speed for the same sensor gain, and Android
 * only promises "ISO 12232:2006" without naming one. The two conventions in use differ by
 * log2(1.40) = 0.485 EV, which is the stable offset seen on some phones.
 */
enum class IsoScaleConvention(val correctionStops: Double) {
    /** Standard output sensitivity; this is what the app's EV formula already assumes. */
    SOS(0.0),

    /** Saturation-based speed: S_sat is 1.40x larger than SOS for an 18% placement. */
    SATURATION(0.485),
}

data class IsoScaleSelection(
    val convention: IsoScaleConvention,
    val residualStops: Double,
    val measuredDeltaStops: Double,
)

/**
 * Chooses the convention whose nominal correction is closest to the measured difference
 * between a trusted reference EV and the phone's raw EV, and returns the remaining offset.
 */
fun selectIsoScaleConvention(measuredDeltaStops: Double): IsoScaleSelection {
    val convention = IsoScaleConvention.values().minByOrNull {
        abs(measuredDeltaStops - it.correctionStops)
    } ?: IsoScaleConvention.SOS
    return IsoScaleSelection(
        convention = convention,
        residualStops = measuredDeltaStops - convention.correctionStops,
        measuredDeltaStops = measuredDeltaStops,
    )
}

/** Incident-light EV100 from illuminance in lux (incident meter constant C = 2.5). */
fun ambientLuxToEv100(lux: Double): Double =
    if (lux > 0.0 && lux.isFinite()) log2(lux / 2.5) else Double.NaN

/**
 * Reflected-light EV100 a meter should read from a Lambertian target of [reflectance] lit by
 * [incidentEv100]. The offset comes from the reflected/incident constants (K = 12.5, C = 2.5):
 * L = reflectance * E / pi, so the reflected EV is the incident EV plus log2(20 * reflectance / pi).
 */
fun targetReflectedEv100(incidentEv100: Double, reflectance: Double): Double =
    if (reflectance > 0.0 && reflectance.isFinite()) {
        incidentEv100 + log2(20.0 * reflectance / Math.PI)
    } else {
        Double.NaN
    }

const val GRAY_CARD_REFLECTANCE = 0.18
const val WHITE_PAPER_REFLECTANCE = 0.85

/**
 * EXIF 2.3 SensitivityType: 1 = SOS, 3 = ISO speed (saturation-like). REI (2) and the
 * combination values (4..7) do not identify a single convention.
 */
fun isoConventionFromSensitivityType(type: Int): IsoScaleConvention? = when (type) {
    1 -> IsoScaleConvention.SOS
    3 -> IsoScaleConvention.SATURATION
    else -> null
}

private fun log2(value: Double): Double = ln(value) / ln(2.0)
