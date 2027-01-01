package com.guangxia.filmtools.core

/**
 * Parsers for the exposure values a digital camera shows. They accept the shapes people
 * actually type ("1/125", "0.5", "2s", "f/8", "400") and reject anything non-positive.
 */
object ExposureInput {
    fun parseShutterSeconds(text: String): Double? {
        val value = text.trim().lowercase().removeSuffix("s").trim()
        if (value.isEmpty()) return null
        val seconds = if ('/' in value) {
            val parts = value.split('/')
            if (parts.size != 2) return null
            val numerator = parts[0].trim().toDoubleOrNull() ?: return null
            val denominator = parts[1].trim().toDoubleOrNull() ?: return null
            if (denominator == 0.0) return null
            numerator / denominator
        } else {
            value.toDoubleOrNull() ?: return null
        }
        return seconds.takeIf { it > 0.0 && it.isFinite() }
    }

    fun parseAperture(text: String): Double? =
        text.trim().lowercase().removePrefix("f/").trim().toDoubleOrNull()
            ?.takeIf { it > 0.0 && it.isFinite() }

    fun parseIso(text: String): Int? =
        text.trim().toIntOrNull()?.takeIf { it > 0 }
}
