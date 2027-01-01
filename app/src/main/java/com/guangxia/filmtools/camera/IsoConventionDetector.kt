package com.guangxia.filmtools.camera

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import androidx.exifinterface.media.ExifInterface
import com.guangxia.filmtools.core.IsoScaleConvention
import com.guangxia.filmtools.core.isoConventionFromSensitivityType
import java.io.File

/**
 * What the device itself says about its ISO convention, if anything.
 *
 * Android has no standard field for this. Two places can still carry a declaration: a vendor
 * camera2 metadata key (rare, undocumented) and the EXIF 2.3 SensitivityType tag written into
 * a captured JPEG/DNG. A null [convention] means "not declared", not "SOS".
 */
data class IsoConventionDetection(
    val convention: IsoScaleConvention?,
    val source: String,
    val detail: String,
)

object IsoConventionDetector {
    fun fromCameraMetadata(context: Context, cameraId: String): IsoConventionDetection {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return IsoConventionDetection(null, "camera_metadata", "no camera service")
        val chars = runCatching { manager.getCameraCharacteristics(cameraId) }.getOrNull()
            ?: return IsoConventionDetection(null, "camera_metadata", "no characteristics")
        val characteristicKeys = chars.keys
        val names = buildList {
            addAll(characteristicKeys.map { it.name })
            addAll(chars.availableCaptureRequestKeys.orEmpty().map { it.name })
            addAll(chars.availableCaptureResultKeys.orEmpty().map { it.name })
        }.distinct()
        val interesting = names.filter { name ->
            val n = name.lowercase()
            n.contains("sensitivitytype") ||
                n.contains("sensitivity_type") ||
                n.contains("sos") ||
                n.contains("rei") ||
                n.contains("saturation") ||
                (n.contains("sensitivity") && (n.contains("mode") || n.contains("type") || n.contains("standard"))) ||
                (n.contains("iso") && (n.contains("mode") || n.contains("type") || n.contains("standard")))
        }
        val details = interesting.map { name ->
            val value = characteristicKeys.firstOrNull { it.name == name }?.let { key ->
                runCatching { chars.getAny(key) }.getOrNull()
            }
            "$name=$value"
        }
        val typeValue = interesting.firstOrNull {
            val n = it.lowercase()
            n.contains("sensitivitytype") || n.contains("sensitivity_type")
        }?.let { name ->
            characteristicKeys.firstOrNull { it.name == name }?.let { key ->
                runCatching { chars.getAny(key) }.getOrNull()
            }
        }?.toString()?.toIntOrNull()
        val convention = when {
            typeValue != null -> isoConventionFromSensitivityType(typeValue)
            interesting.any { it.lowercase().contains("sos") } -> IsoScaleConvention.SOS
            interesting.any { it.lowercase().contains("saturation") } -> IsoScaleConvention.SATURATION
            else -> null
        }
        return IsoConventionDetection(
            convention = convention,
            source = "camera_metadata",
            detail = details.takeIf { it.isNotEmpty() }
                ?.joinToString("; ")
                ?: "no ISO-related keys (${names.size} scanned)",
        )
    }

    fun fromExif(file: File): IsoConventionDetection = runCatching {
        val exif = ExifInterface(file)
        val type = exif.getAttributeInt(ExifInterface.TAG_SENSITIVITY_TYPE, 0)
        val sos = exif.getAttributeInt(ExifInterface.TAG_STANDARD_OUTPUT_SENSITIVITY, 0)
        val rei = exif.getAttributeInt(ExifInterface.TAG_RECOMMENDED_EXPOSURE_INDEX, 0)
        val isoSpeed = exif.getAttributeInt(ExifInterface.TAG_ISO_SPEED, 0)
        val photographic = exif.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0)
        IsoConventionDetection(
            convention = isoConventionFromSensitivityType(type),
            source = "exif",
            detail = "SensitivityType=$type sos=$sos rei=$rei isoSpeed=$isoSpeed photographic=$photographic",
        )
    }.getOrElse { error ->
        IsoConventionDetection(null, "exif", "read failed: ${error.message}")
    }

    @Suppress("UNCHECKED_CAST")
    private fun CameraCharacteristics.getAny(key: CameraCharacteristics.Key<*>): Any? =
        runCatching { get(key as CameraCharacteristics.Key<Any>) }.getOrNull()
}
