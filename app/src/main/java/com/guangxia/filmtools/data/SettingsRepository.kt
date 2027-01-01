package com.guangxia.filmtools.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.guangxia.filmtools.camera.SavedPtcProfile
import com.guangxia.filmtools.core.DistanceUnit
import com.guangxia.filmtools.core.IsoScaleConvention
import com.guangxia.filmtools.core.MeteringMode
import com.guangxia.filmtools.core.QuantumRadiometry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore by preferencesDataStore("settings")

data class AppSettings(
    val evCalibration: Double = 0.0,
    val isoConvention: IsoScaleConvention = IsoScaleConvention.SOS,
    val isoCalibrationCompleted: Boolean = true,
    val isoDetectionCompleted: Boolean = true,
    val ptcProfile: SavedPtcProfile? = null,
    val meteringMode: MeteringMode = MeteringMode.AVERAGE,
    val distanceUnit: DistanceUnit = DistanceUnit.METERS,
)

class SettingsRepository(private val context: Context) {
    private object Keys {
        val calibration = doublePreferencesKey("ev_calibration")
        val isoConvention = stringPreferencesKey("iso_convention")
        val isoCalibrationCompleted = booleanPreferencesKey("iso_calibration_completed")
        val isoDetectionCompleted = booleanPreferencesKey("iso_detection_completed")
        val meteringMode = stringPreferencesKey("metering_mode")
        val distanceUnit = stringPreferencesKey("distance_unit")

        val ptcCameraId = stringPreferencesKey("ptc_camera_id")
        val ptcGainPerIso = doublePreferencesKey("ptc_gain_per_iso")
        val ptcCalIso = intPreferencesKey("ptc_cal_iso")
        val ptcFullWellAtMinIso = doublePreferencesKey("ptc_full_well_min_iso")
        val ptcTrueBaseIsoSat = doublePreferencesKey("ptc_true_base_iso_sat")
        val ptcRho1 = doublePreferencesKey("ptc_rho1")
        val ptcPixelAreaUm2 = doublePreferencesKey("ptc_pixel_area_um2")
    }

    val settings: Flow<AppSettings> = context.settingsDataStore.data.map { prefs ->
        val ptcCamId = prefs[Keys.ptcCameraId]
        val ptcGain = prefs[Keys.ptcGainPerIso]
        val ptcArea = prefs[Keys.ptcPixelAreaUm2]
        val ptc = if (
            !ptcCamId.isNullOrBlank() &&
            ptcGain != null && ptcGain.isFinite() && ptcGain > 0.0 &&
            ptcArea != null && ptcArea.isFinite() && ptcArea > 0.0
        ) {
            SavedPtcProfile(
                cameraId = ptcCamId,
                gainPerIso = ptcGain,
                calIso = prefs[Keys.ptcCalIso] ?: 800,
                fullWellAtMinIso = prefs[Keys.ptcFullWellAtMinIso] ?: 0.0,
                trueBaseIsoSat = prefs[Keys.ptcTrueBaseIsoSat] ?: 0.0,
                rho1 = prefs[Keys.ptcRho1] ?: 0.0,
                pixelAreaUm2 = ptcArea,
            )
        } else {
            null
        }
        AppSettings(
            evCalibration = QuantumRadiometry.clampCalibrationEv(prefs[Keys.calibration] ?: 0.0),
            isoConvention = prefs[Keys.isoConvention]
                ?.let { runCatching { IsoScaleConvention.valueOf(it) }.getOrNull() }
                ?: IsoScaleConvention.SOS,
            isoCalibrationCompleted = prefs[Keys.isoCalibrationCompleted]
                ?: prefs.contains(Keys.calibration),
            isoDetectionCompleted = prefs[Keys.isoDetectionCompleted] ?: false,
            ptcProfile = ptc,
            meteringMode = prefs[Keys.meteringMode]
                ?.let { runCatching { MeteringMode.valueOf(it) }.getOrNull() }
                ?: MeteringMode.AVERAGE,
            distanceUnit = prefs[Keys.distanceUnit]
                ?.let { runCatching { DistanceUnit.valueOf(it) }.getOrNull() }
                ?: DistanceUnit.METERS,
        )
    }

    suspend fun setCalibration(value: Double) = context.settingsDataStore.edit {
        it[Keys.calibration] = QuantumRadiometry.clampCalibrationEv(value)
    }

    suspend fun setPtcProfile(profile: SavedPtcProfile) = context.settingsDataStore.edit {
        it[Keys.ptcCameraId] = profile.cameraId
        it[Keys.ptcGainPerIso] = profile.gainPerIso
        it[Keys.ptcCalIso] = profile.calIso
        it[Keys.ptcFullWellAtMinIso] = profile.fullWellAtMinIso
        it[Keys.ptcTrueBaseIsoSat] = profile.trueBaseIsoSat
        it[Keys.ptcRho1] = profile.rho1
        it[Keys.ptcPixelAreaUm2] = profile.pixelAreaUm2
    }

    suspend fun clearPtcProfile() = context.settingsDataStore.edit {
        it.remove(Keys.ptcCameraId)
        it.remove(Keys.ptcGainPerIso)
        it.remove(Keys.ptcCalIso)
        it.remove(Keys.ptcFullWellAtMinIso)
        it.remove(Keys.ptcTrueBaseIsoSat)
        it.remove(Keys.ptcRho1)
        it.remove(Keys.ptcPixelAreaUm2)
    }

    suspend fun setIsoCalibration(convention: IsoScaleConvention, residualStops: Double) =
        context.settingsDataStore.edit {
            it[Keys.calibration] = QuantumRadiometry.clampCalibrationEv(residualStops)
            it[Keys.isoConvention] = convention.name
            it[Keys.isoCalibrationCompleted] = true
            it[Keys.isoDetectionCompleted] = true
        }

    suspend fun setIsoConventionFromDetection(value: IsoScaleConvention) =
        context.settingsDataStore.edit {
            it[Keys.isoConvention] = value.name
            it[Keys.isoCalibrationCompleted] = true
            it[Keys.isoDetectionCompleted] = true
        }

    suspend fun setIsoDetectionCompleted() =
        context.settingsDataStore.edit { it[Keys.isoDetectionCompleted] = true }

    suspend fun setIsoConvention(value: IsoScaleConvention) =
        context.settingsDataStore.edit { it[Keys.isoConvention] = value.name }

    suspend fun setMeteringMode(value: MeteringMode) =
        context.settingsDataStore.edit { it[Keys.meteringMode] = value.name }

    suspend fun setDistanceUnit(value: DistanceUnit) =
        context.settingsDataStore.edit { it[Keys.distanceUnit] = value.name }
}
