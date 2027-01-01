package com.guangxia.filmtools.ui

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.guangxia.filmtools.camera.QuantumRawMeasurement
import com.guangxia.filmtools.camera.RawCameraReading
import com.guangxia.filmtools.camera.ReflectiveMeterReading
import com.guangxia.filmtools.camera.effectiveSensitivity
import com.guangxia.filmtools.core.DistanceUnit
import com.guangxia.filmtools.core.ExposureCalculator
import com.guangxia.filmtools.core.IsoScaleConvention
import com.guangxia.filmtools.core.MeterReading
import com.guangxia.filmtools.core.MeterReadingSource
import com.guangxia.filmtools.core.MeteringMode
import com.guangxia.filmtools.core.QuantumRadiometry
import com.guangxia.filmtools.core.ReadingStatus
import com.guangxia.filmtools.data.AppSettings
import com.guangxia.filmtools.data.CameraEntity
import com.guangxia.filmtools.data.CameraRepository
import com.guangxia.filmtools.data.CameraWithRolls
import com.guangxia.filmtools.data.FilmRollEntity
import com.guangxia.filmtools.data.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln

class MainViewModel(
    private val cameraRepository: CameraRepository,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {
    val settings: StateFlow<AppSettings> = settingsRepository.settings.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        AppSettings(),
    )
    val cameras: StateFlow<List<CameraWithRolls>> = cameraRepository.cameras.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        emptyList(),
    )

    private val _meterReading = MutableStateFlow<MeterReading?>(null)
    val meterReading = _meterReading.asStateFlow()
    private val samples = ArrayDeque<RawCameraReading>()
    private val _cameraError = MutableStateFlow<String?>(null)
    val cameraError = _cameraError.asStateFlow()
    private val _isMeasuring = MutableStateFlow(false)
    val isMeasuring = _isMeasuring.asStateFlow()
    private val _measuringStatus = MutableStateFlow<String?>(null)
    val measuringStatus = _measuringStatus.asStateFlow()
    private val _lastReflectiveReading = MutableStateFlow<ReflectiveMeterReading?>(null)
    val lastReflectiveReading = _lastReflectiveReading.asStateFlow()
    private val _lastQuantumReading = MutableStateFlow<QuantumRawMeasurement?>(null)
    val lastQuantumReading = _lastQuantumReading.asStateFlow()
    private var appliedCalibration = settings.value.evCalibration
    var exposureLocked = false
        private set

    @Synchronized
    fun acceptQuantumReading(
        raw: QuantumRawMeasurement,
        mode: MeteringMode = settings.value.meteringMode,
        onLog: (String) -> Unit = {},
    ) {
        raw.newPtcProfile?.let { newPtc ->
            viewModelScope.launch { settingsRepository.setPtcProfile(newPtc) }
        }
        if (!shouldAcceptCameraReading(exposureLocked, _meterReading.value != null)) {
            onLog("QUANTUM_RAW_DROP reason=exposure_locked")
            return
        }
        _lastQuantumReading.value = raw
        _cameraError.value = null

        val outOfRange = raw.status == ReadingStatus.TOO_BRIGHT ||
            raw.status == ReadingStatus.TOO_DARK ||
            raw.status == ReadingStatus.UNAVAILABLE ||
            !raw.baseEv100.isFinite()

        if (outOfRange) {
            onLog(
                String.format(
                    Locale.US,
                    "QUANTUM_RAW mode=%s status=%s ap=%.2f tMs=%.2f iso=%d rawDN=%.2f norm=%.4f sat=%.3f frames=%d ms=%d",
                    mode.name,
                    raw.status.name,
                    raw.aperture,
                    raw.exposureSeconds * 1000.0,
                    raw.appliedIso,
                    raw.meanSignalDn,
                    raw.normalizedSignal,
                    raw.saturatedFraction,
                    raw.framesUsed,
                    raw.elapsedMs,
                ),
            )
            _meterReading.value = MeterReading(
                aperture = raw.aperture,
                exposureSeconds = raw.exposureSeconds,
                sensorIso = raw.appliedIso,
                ev100 = Double.NaN,
                status = raw.status,
                source = MeterReadingSource.QUANTUM_RAW,
                baseEv100 = Double.NaN,
            )
            return
        }

        // Quantum RAW is ISO-free, so only the user's fine evCalibration offset is applied.
        val cal = settings.value.evCalibration
        appliedCalibration = cal
        val finalEv100 = raw.baseEv100 + cal
        onLog(
            String.format(
                Locale.US,
                "QUANTUM_RAW mode=%s status=NORMAL ev100=%.3f ev400=%.3f baseEv=%.3f cal=%+.2f ap=%.2f tMs=%.2f iso=%d rawDN=%.2f norm=%.4f Ne=%.1f g=%.5f rho1=%.4f sat=%.3f frames=%d ms=%d",
                mode.name,
                finalEv100,
                finalEv100 + 2.0,
                raw.baseEv100,
                cal,
                raw.aperture,
                raw.exposureSeconds * 1000.0,
                raw.appliedIso,
                raw.meanSignalDn,
                raw.normalizedSignal,
                raw.electronsPerPixel,
                raw.gainDnPerElectron,
                raw.rho1,
                raw.saturatedFraction,
                raw.framesUsed,
                raw.elapsedMs,
            ),
        )
        _meterReading.value = MeterReading(
            aperture = raw.aperture,
            exposureSeconds = raw.exposureSeconds,
            sensorIso = raw.appliedIso,
            ev100 = finalEv100,
            status = ReadingStatus.NORMAL,
            source = MeterReadingSource.QUANTUM_RAW,
            baseEv100 = raw.baseEv100,
        )
    }

    @Synchronized
    fun acceptCameraReading(raw: RawCameraReading, onLog: (String) -> Unit = {}) {
        if (!shouldAcceptCameraReading(exposureLocked, _meterReading.value != null)) {
            Log.d("GuangXiaMeter", "phase=vm_compat_drop reason=exposure_locked")
            return
        }
        if (samples.size == COMPATIBILITY_BATCH_SIZE) samples.removeFirst()
        samples.addLast(raw)
        if (samples.size < COMPATIBILITY_BATCH_SIZE) return
        if (!compatibilityBatchIsConsistent(samples)) {
            samples.clear()
            _meterReading.value = null
            _cameraError.value = "设备自动曝光参数不一致，请保持取景稳定后重试"
            onLog("COMPAT_AE status=INCONSISTENT")
            return
        }
        val ordered = samples.sortedBy {
            ExposureCalculator.ev100(
                it.aperture,
                it.exposureSeconds,
                effectiveSensitivity(it.iso, it.diagnostics?.postRawSensitivityBoost),
            )
        }
        val middle = ordered[ordered.size / 2]
        val effectiveIso = effectiveSensitivity(middle.iso, middle.diagnostics?.postRawSensitivityBoost)
        val rawEv = ExposureCalculator.ev100(middle.aperture, middle.exposureSeconds, effectiveIso)
        appliedCalibration = settings.value.evCalibration
        val calibrationStops = settings.value.evCalibration + settings.value.isoConvention.correctionStops
        val finalEv100 = rawEv + calibrationStops
        val diagnostics = middle.diagnostics
        onLog(
            String.format(
                Locale.US,
                "COMPAT_AE mode=%s status=%s ev100=%.3f ev400=%.3f baseEv=%.3f cal=%+.2f ap=%.2f tMs=%.2f iso=%d y=%.1f aeMode=%s boost=%s",
                settings.value.meteringMode.name,
                middle.status.name,
                finalEv100,
                finalEv100 + 2.0,
                rawEv,
                calibrationStops,
                middle.aperture,
                middle.exposureSeconds * 1000.0,
                effectiveIso,
                middle.regionLuminance ?: Double.NaN,
                diagnostics?.aeMode?.toString() ?: "?",
                diagnostics?.postRawSensitivityBoost?.toString() ?: "?",
            ),
        )
        _meterReading.value = MeterReading(
            aperture = middle.aperture,
            exposureSeconds = middle.exposureSeconds,
            sensorIso = effectiveIso,
            ev100 = finalEv100,
            status = middle.status,
            source = MeterReadingSource.SYSTEM_AE_COMPATIBILITY,
            baseEv100 = rawEv,
        )
        _cameraError.value = null
    }

    fun acceptReflectiveReading(raw: ReflectiveMeterReading, onLog: (String) -> Unit = {}) {
        if (!shouldAcceptCameraReading(exposureLocked, _meterReading.value != null)) {
            return
        }
        _lastReflectiveReading.value = raw
        appliedCalibration = settings.value.evCalibration
        val calibrationStops = settings.value.evCalibration + settings.value.isoConvention.correctionStops
        val finalEv100 = raw.sceneEv100 + calibrationStops
        onLog(
            String.format(
                Locale.US,
                "AE_PRIORITY status=NORMAL ev100=%.3f ev400=%.3f baseEv=%.3f cal=%+.2f ap=%.2f tMs=%.2f iso=%d y=%.1f spread=%.3f",
                finalEv100,
                finalEv100 + 2.0,
                raw.sceneEv100,
                calibrationStops,
                raw.aperture,
                raw.exposureSeconds * 1000.0,
                raw.sensitivity,
                raw.aeTargetY,
                raw.stabilitySpreadStops,
            ),
        )
        _cameraError.value = null
        _meterReading.value = MeterReading(
            aperture = raw.aperture,
            exposureSeconds = raw.exposureSeconds,
            sensorIso = raw.sensitivity,
            ev100 = finalEv100,
            status = ReadingStatus.NORMAL,
            source = MeterReadingSource.AE_SENSITIVITY_PRIORITY,
            baseEv100 = raw.sceneEv100,
        )
    }

    fun setCameraError(message: String?) { _cameraError.value = message }
    fun setMeasuring(measuring: Boolean, status: String? = null) {
        _isMeasuring.value = measuring
        _measuringStatus.value = status
    }
    fun setExposureLocked(value: Boolean) { exposureLocked = value }

    @Synchronized
    fun beginMeterMeasurement() {
        samples.clear()
        _cameraError.value = null
    }

    @Synchronized
    fun clearMeterSamples() {
        samples.clear()
        _meterReading.value = null
        _lastReflectiveReading.value = null
        _lastQuantumReading.value = null
    }

    fun setMeteringMode(value: MeteringMode) = viewModelScope.launch {
        clearMeterSamples()
        settingsRepository.setMeteringMode(value)
    }

    @Synchronized
    fun setCalibration(value: Double) {
        val calibrated = QuantumRadiometry.clampCalibrationEv(value)
        appliedCalibration = calibrated
        _meterReading.value = _meterReading.value?.let { current ->
            if (!current.baseEv100.isFinite()) {
                current
            } else {
                val conventionOffset = if (current.source == MeterReadingSource.QUANTUM_RAW) {
                    0.0
                } else {
                    settings.value.isoConvention.correctionStops
                }
                current.copy(ev100 = current.baseEv100 + conventionOffset + calibrated)
            }
        }
        viewModelScope.launch { settingsRepository.setCalibration(calibrated) }
    }

    @Synchronized
    fun applySimpleDeviceCalibration(offsetEv: Double) {
        val calibrated = QuantumRadiometry.clampCalibrationEv(offsetEv)
        appliedCalibration = calibrated
        _meterReading.value = _meterReading.value?.let { current ->
            if (current.baseEv100.isFinite()) {
                current.copy(ev100 = current.baseEv100 + calibrated)
            } else {
                current
            }
        }
        viewModelScope.launch { settingsRepository.setCalibration(calibrated) }
    }

    /** Stores the convention picked by the digital-camera calibration and its residual offset. */
    @Synchronized
    fun applyIsoCalibration(convention: IsoScaleConvention, residualStops: Double) {
        val residual = QuantumRadiometry.clampCalibrationEv(residualStops)
        appliedCalibration = residual
        _meterReading.value = _meterReading.value?.let {
            if (!it.baseEv100.isFinite()) it
            else if (it.source == MeterReadingSource.QUANTUM_RAW) {
                it.copy(ev100 = it.baseEv100 + residual + convention.correctionStops)
            } else {
                it.copy(ev100 = it.baseEv100 + convention.correctionStops + residual)
            }
        }
        viewModelScope.launch { settingsRepository.setIsoCalibration(convention, residual) }
    }

    @Synchronized
    fun applyDetectedIsoConvention(convention: IsoScaleConvention) {
        appliedCalibration = settings.value.evCalibration
        _meterReading.value = _meterReading.value?.let {
            if (!it.baseEv100.isFinite() || it.source == MeterReadingSource.QUANTUM_RAW) it
            else it.copy(ev100 = it.baseEv100 + convention.correctionStops + appliedCalibration)
        }
        viewModelScope.launch { settingsRepository.setIsoConventionFromDetection(convention) }
    }

    fun markIsoDetectionCompleted() {
        viewModelScope.launch { settingsRepository.setIsoDetectionCompleted() }
    }

    @Synchronized
    fun setIsoConvention(convention: IsoScaleConvention) {
        if (settings.value.isoConvention == convention) return
        _meterReading.value = _meterReading.value?.let {
            if (!it.baseEv100.isFinite() || it.source == MeterReadingSource.QUANTUM_RAW) it
            else it.copy(ev100 = it.baseEv100 + convention.correctionStops + appliedCalibration)
        }
        viewModelScope.launch { settingsRepository.setIsoConvention(convention) }
    }

    fun setDistanceUnit(value: DistanceUnit) = viewModelScope.launch {
        settingsRepository.setDistanceUnit(value)
    }

    fun addCamera(name: String, model: String) = viewModelScope.launch {
        cameraRepository.addCamera(name, model)
    }
    fun updateCamera(camera: CameraEntity) = viewModelScope.launch {
        cameraRepository.updateCamera(camera)
    }
    fun deleteCamera(camera: CameraEntity) = viewModelScope.launch {
        cameraRepository.deleteCamera(camera)
    }
    fun loadFilm(film: FilmRollEntity, onError: (String) -> Unit = {}) = viewModelScope.launch {
        runCatching { cameraRepository.loadFilm(film) }.onFailure {
            onError(it.message ?: "装卷失败")
        }
    }
    fun updateFilm(film: FilmRollEntity) = viewModelScope.launch {
        cameraRepository.updateFilm(film)
    }
    fun unloadFilm(film: FilmRollEntity, epochDay: Long) = viewModelScope.launch {
        cameraRepository.unloadFilm(film, epochDay)
    }
}

internal fun shouldAcceptCameraReading(exposureLocked: Boolean, hasReading: Boolean): Boolean =
    !exposureLocked || !hasReading

private const val COMPATIBILITY_BATCH_SIZE = 3

internal fun compatibilityBatchIsConsistent(readings: Collection<RawCameraReading>): Boolean {
    if (readings.size < COMPATIBILITY_BATCH_SIZE) return false
    val evValues = readings.map {
        ExposureCalculator.ev100(
            it.aperture,
            it.exposureSeconds,
            effectiveSensitivity(it.iso, it.diagnostics?.postRawSensitivityBoost),
        )
    }
    if (evValues.any { !it.isFinite() } || evValues.max() - evValues.min() > 0.35) return false
    val yValues = readings.mapNotNull { it.regionLuminance?.takeIf { y -> y.isFinite() && y > 0.0 } }
    if (yValues.size != readings.size) return false
    val ySpreadStops = abs(ln(yValues.max() / yValues.min()) / ln(2.0))
    return ySpreadStops <= 0.35
}

class MainViewModelFactory(
    private val cameraRepository: CameraRepository,
    private val settingsRepository: SettingsRepository,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
        MainViewModel(cameraRepository, settingsRepository) as T
}
