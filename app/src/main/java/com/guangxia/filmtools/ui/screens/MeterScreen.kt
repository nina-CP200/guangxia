package com.guangxia.filmtools.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.guangxia.filmtools.BuildConfig
import com.guangxia.filmtools.camera.CameraMeterController
import com.guangxia.filmtools.camera.FastRawCameraController
import com.guangxia.filmtools.camera.MeterLogStore
import com.guangxia.filmtools.camera.RawHardwareProfile
import com.guangxia.filmtools.camera.SavedPtcProfile
import com.guangxia.filmtools.camera.ShotNoiseRawMeter
import com.guangxia.filmtools.core.ExposureCalculator
import com.guangxia.filmtools.core.ExposurePriority
import com.guangxia.filmtools.core.ExposureResult
import com.guangxia.filmtools.core.MeterReading
import com.guangxia.filmtools.core.MeterReadingSource
import com.guangxia.filmtools.core.MeteringMode
import com.guangxia.filmtools.core.ReadingStatus
import com.guangxia.filmtools.data.AppSettings
import com.guangxia.filmtools.ui.MainViewModel
import com.guangxia.filmtools.ui.components.AboutLicenseSheet
import com.guangxia.filmtools.ui.components.DigitalCameraCalibrationDialog
import com.guangxia.filmtools.ui.components.KnurlSide
import com.guangxia.filmtools.ui.components.LeicaTextAction
import com.guangxia.filmtools.ui.components.MechanicalDrumWheel
import com.guangxia.filmtools.ui.theme.Carbon
import com.guangxia.filmtools.ui.theme.ControlShape
import com.guangxia.filmtools.ui.theme.Danger
import com.guangxia.filmtools.ui.theme.InstrumentShape
import com.guangxia.filmtools.ui.theme.LeicaRed
import com.guangxia.filmtools.ui.theme.Muted
import com.guangxia.filmtools.ui.theme.MutedDim
import com.guangxia.filmtools.ui.theme.Panel
import com.guangxia.filmtools.ui.theme.PanelRaised
import com.guangxia.filmtools.ui.theme.PanelSoft
import com.guangxia.filmtools.ui.theme.Paper
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeterScreen(
    viewModel: MainViewModel,
    settings: AppSettings,
    reading: MeterReading?,
    cameraError: String?,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasPermission = it
    }
    LaunchedEffect(Unit) {
        viewModel.setExposureLocked(false)
        if (!hasPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        hasPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }

    val isMeasuring by viewModel.isMeasuring.collectAsStateWithLifecycle()
    val measuringStatus by viewModel.measuringStatus.collectAsStateWithLifecycle()

    var priority by rememberSaveable { mutableStateOf(ExposurePriority.APERTURE) }
    var filmIso by rememberSaveable { mutableIntStateOf(400) }
    var apertureIndex by rememberSaveable { mutableIntStateOf(15) } // f/5.6
    var shutterIndex by rememberSaveable { mutableIntStateOf(39) } // 1/250
    var exposurePointX by rememberSaveable { mutableFloatStateOf(0.5f) }
    var exposurePointY by rememberSaveable { mutableFloatStateOf(0.5f) }
    var measureRequest by remember { mutableIntStateOf(0) }
    var ptcRecalRequest by remember { mutableIntStateOf(0) }

    var showIsoSheet by rememberSaveable { mutableStateOf(false) }
    var isoSheetUnlocked by remember { mutableStateOf(false) }
    var showCalibrationSheet by rememberSaveable { mutableStateOf(false) }
    var showDigitalCalibration by rememberSaveable { mutableStateOf(false) }
    var showAboutSheet by rememberSaveable { mutableStateOf(false) }
    var calibration by remember(settings.evCalibration) { mutableDoubleStateOf(settings.evCalibration) }

    val validReading = reading?.takeIf {
        it.status == ReadingStatus.NORMAL && it.ev100.isFinite()
    }
    val displayEv = validReading?.let { ExposureCalculator.displayEv(it.ev100, filmIso) }

    val result: ExposureResult? = displayEv?.let { ev ->
        if (priority == ExposurePriority.APERTURE) {
            ExposureCalculator.shutterForDisplayEv(ev, ExposureCalculator.apertures[apertureIndex])
        } else {
            ExposureCalculator.apertureForDisplayEv(ev, ExposureCalculator.shutters[shutterIndex])
        }
    }

    // Keep the recommended wheel index synced to the latest calculation so it smoothly spins into place.
    val displayedShutterIndex = remember(priority, shutterIndex, result) {
        if (priority == ExposurePriority.APERTURE && result != null) {
            ExposureCalculator.shutters.indices.minBy { i ->
                abs(ln(ExposureCalculator.shutters[i] / result.exactValue.coerceAtLeast(1e-6)))
            }
        } else {
            shutterIndex
        }
    }
    val displayedApertureIndex = remember(priority, apertureIndex, result) {
        if (priority == ExposurePriority.SHUTTER && result != null) {
            ExposureCalculator.apertures.indices.minBy { i ->
                abs(ln(ExposureCalculator.apertures[i] / result.exactValue.coerceAtLeast(1e-6)))
            }
        } else {
            apertureIndex
        }
    }

    // Brief optical shutter blink on new reading arrival.
    val blinkAlpha = remember { Animatable(0f) }
    LaunchedEffect(reading) {
        if (reading != null && reading.status == ReadingStatus.NORMAL) {
            blinkAlpha.snapTo(0.28f)
            blinkAlpha.animateTo(0f, tween(200))
        }
    }

    val apertureLabels = remember { ExposureCalculator.apertures.map { "f/${formatAperture(it)}" } }
    val shutterLabels = remember { ExposureCalculator.shutters.map(ExposureCalculator::formatShutter) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Carbon),
    ) {
        // 1. HUGE FULL-BLEED OPTICAL VIEWFINDER (expands to occupy maximum vertical space)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Panel),
        ) {
            when {
                hasPermission -> CameraPreview(
                    mode = settings.meteringMode,
                    savedPtcProfile = settings.ptcProfile,
                    viewModel = viewModel,
                    measureRequest = measureRequest,
                    ptcRecalRequest = ptcRecalRequest,
                    exposurePointX = exposurePointX,
                    exposurePointY = exposurePointY,
                    onExposurePointChange = { x, y ->
                        exposurePointX = x
                        exposurePointY = y
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    },
                )
                else -> PermissionPanel(
                    onRequest = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                    onSettings = {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
                        )
                    },
                )
            }

            // Subtle top scrim so overlaid EV and Calibration remain legible over bright skies
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(92.dp)
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(Carbon.copy(alpha = 0.68f), Color.Transparent),
                        ),
                    ),
            )

            if (hasPermission) {
                LeicaBrightLines(
                    isSpot = settings.meteringMode == MeteringMode.CENTER,
                    pointX = exposurePointX,
                    pointY = exposurePointY,
                )
            }

            if (blinkAlpha.value > 0.005f) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Paper.copy(alpha = blinkAlpha.value)),
                )
            }

            // Overlaid top telemetry: EV + source (left), Calibration trigger (right)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 10.dp)
                    .align(Alignment.TopCenter),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = displayEv?.let { String.format(Locale.US, "EV %.1f", it) } ?: "EV --",
                        color = Paper,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 13.sp,
                            letterSpacing = 0.8.sp,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                    reading?.source?.let { source ->
                        val tag = when (source) {
                            MeterReadingSource.QUANTUM_RAW -> "RAW"
                            MeterReadingSource.AE_SENSITIVITY_PRIORITY -> "精确"
                            MeterReadingSource.SYSTEM_AE_COMPATIBILITY -> "兼容"
                        }
                        Text(
                            text = tag,
                            color = Paper.copy(alpha = 0.55f),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .heightIn(min = 36.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { showCalibrationSheet = true }
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Text(
                        text = "校准 ${formatCompactSigned(settings.evCalibration)}",
                        color = Paper.copy(alpha = 0.85f),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 12.sp,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }
            }

            if (hasPermission && settings.meteringMode == MeteringMode.CENTER) {
                Text(
                    text = "点画面移动测光点",
                    color = Paper.copy(alpha = 0.52f),
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 10.dp),
                )
            }
        }

        // 2. LIFTED COMPACT SHUTTER ACTION ROW (right beneath viewfinder — prime ergonomic thumb zone!)
        HorizontalDivider(thickness = 0.5.dp, color = PanelSoft)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(68.dp)
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            // Left: Lockable ISO selector
            Row(
                modifier = Modifier
                    .width(96.dp)
                    .heightIn(min = 48.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                    ) {
                        isoSheetUnlocked = false
                        showIsoSheet = true
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = "ISO $filmIso",
                    color = Paper,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 13.sp,
                        fontFeatureSettings = "tnum",
                    ),
                )
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = "调整胶卷 ISO",
                    tint = Muted,
                    modifier = Modifier.size(12.dp),
                )
            }

            // Center: Compact Concentric Leica Mechanical Shutter Ring
            LeicaShutterTrigger(
                isMeasuring = isMeasuring,
                enabled = hasPermission && !isMeasuring,
                onClick = {
                    val nextRequest = measureRequest + 1
                    Log.d(
                        "GuangXiaMeter",
                        "phase=button_tap request=$nextRequest timeMs=${SystemClock.elapsedRealtime()}",
                    )
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    viewModel.beginMeterMeasurement()
                    measureRequest = nextRequest
                },
            )

            // Right: Spot / Average metering toggle
            Row(
                modifier = Modifier
                    .width(96.dp)
                    .heightIn(min = 48.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                    ) {
                        val next = if (settings.meteringMode == MeteringMode.CENTER) {
                            MeteringMode.AVERAGE
                        } else {
                            exposurePointX = 0.5f
                            exposurePointY = 0.5f
                            MeteringMode.CENTER
                        }
                        viewModel.setMeteringMode(next)
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
            ) {
                Box(
                    modifier = Modifier
                        .size(5.dp)
                        .background(
                            if (settings.meteringMode == MeteringMode.CENTER) LeicaRed else MutedDim,
                            CircleShape,
                        ),
                )
                Text(
                    text = if (settings.meteringMode == MeteringMode.CENTER) "点测光" else "全局平均",
                    color = Paper,
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                )
            }
        }

        // 3. DUAL LINKED SPINNING MECHANICAL DRUM WHEELS (Fixed Left: Aperture | Fixed Right: Shutter)
        HorizontalDivider(thickness = 0.5.dp, color = PanelSoft)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val isApManual = priority == ExposurePriority.APERTURE
            MechanicalDrumWheel(
                label = "光圈",
                roleTag = if (isApManual) "手动" else "推荐",
                isManual = isApManual,
                values = apertureLabels,
                selectedIndex = displayedApertureIndex,
                onIndexChange = { newIdx ->
                    apertureIndex = newIdx
                    if (priority != ExposurePriority.APERTURE) {
                        priority = ExposurePriority.APERTURE
                    }
                },
                onHeaderClick = {
                    if (priority != ExposurePriority.APERTURE) {
                        apertureIndex = displayedApertureIndex
                        priority = ExposurePriority.APERTURE
                    }
                },
                placeholder = !isApManual && validReading == null,
                knurlSide = KnurlSide.LEFT,
                rowHeight = 40.dp,
                surfaceColor = Carbon,
                modifier = Modifier.weight(1f),
            )

            Box(
                modifier = Modifier
                    .width(0.5.dp)
                    .height(92.dp)
                    .background(PanelSoft),
            )

            MechanicalDrumWheel(
                label = "快门",
                roleTag = if (!isApManual) "手动" else "推荐",
                isManual = !isApManual,
                values = shutterLabels,
                selectedIndex = displayedShutterIndex,
                onIndexChange = { newIdx ->
                    shutterIndex = newIdx
                    if (priority != ExposurePriority.SHUTTER) {
                        priority = ExposurePriority.SHUTTER
                    }
                },
                onHeaderClick = {
                    if (priority != ExposurePriority.SHUTTER) {
                        shutterIndex = displayedShutterIndex
                        priority = ExposurePriority.SHUTTER
                    }
                },
                placeholder = isApManual && validReading == null,
                knurlSide = KnurlSide.RIGHT,
                rowHeight = 40.dp,
                surfaceColor = Carbon,
                modifier = Modifier.weight(1f),
            )
        }

        // 4. COMPACT DEVIATION HAIRLINE / STATUS STRIP
        MeterStatusBar(
            reading = reading,
            result = result,
            isMeasuring = isMeasuring,
            measuringStatus = measuringStatus,
            cameraError = cameraError,
            priority = priority,
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .padding(horizontal = 24.dp),
        )
    }

    // Lockable ISO Modal Bottom Sheet
    if (showIsoSheet) {
        ModalBottomSheet(
            onDismissRequest = {
                showIsoSheet = false
                isoSheetUnlocked = false
            },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Panel,
            shape = InstrumentShape,
            dragHandle = null,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("胶卷感光度 · ISO", color = Paper, style = MaterialTheme.typography.titleMedium)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .heightIn(min = 36.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { isoSheetUnlocked = !isoSheetUnlocked },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = if (isoSheetUnlocked) Icons.Rounded.LockOpen else Icons.Rounded.Lock,
                                contentDescription = null,
                                tint = if (isoSheetUnlocked) Muted else LeicaRed,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = if (isoSheetUnlocked) "已解锁" else "点击解锁",
                                color = if (isoSheetUnlocked) Muted else LeicaRed,
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                        LeicaTextAction(
                            text = "完成",
                            onClick = {
                                showIsoSheet = false
                                isoSheetUnlocked = false
                            },
                        )
                    }
                }
                HorizontalDivider(thickness = 0.5.dp, color = PanelSoft)
                MechanicalDrumWheel(
                    label = "ISO",
                    roleTag = if (isoSheetUnlocked) "上下滚动" else "已锁定防误触",
                    isManual = isoSheetUnlocked,
                    locked = !isoSheetUnlocked,
                    values = isoValues.map(Int::toString),
                    selectedIndex = isoValues.indexOf(filmIso).coerceAtLeast(0),
                    onIndexChange = { filmIso = isoValues[it] },
                    knurlSide = KnurlSide.LEFT,
                    rowHeight = 44.dp,
                    surfaceColor = Panel,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }

    // Calibration Modal Bottom Sheet
    if (showCalibrationSheet) {
        ModalBottomSheet(
            onDismissRequest = { showCalibrationSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Panel,
            shape = InstrumentShape,
            dragHandle = null,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("测光校准", color = Paper, style = MaterialTheme.typography.titleMedium)
                    LeicaTextAction(text = "关闭", color = Muted, onClick = { showCalibrationSheet = false })
                }

                HorizontalDivider(thickness = 0.5.dp, color = PanelSoft)

                Text(
                    text = settings.ptcProfile?.let { ptc ->
                        String.format(
                            Locale.US,
                            "量子物理自测已完成 · 基底 ISO %.1f · 满阱 %.0f e⁻",
                            ptc.trueBaseIsoSat,
                            ptc.fullWellAtMinIso,
                        )
                    } ?: "首次测光将自动完成传感器物理自测",
                    color = Muted,
                    style = MaterialTheme.typography.bodySmall,
                )

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("EV 偏移微调", color = Paper, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "${formatSigned(calibration)} 档",
                            color = if (abs(calibration) < 0.005) Muted else LeicaRed,
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    Slider(
                        value = calibration.toFloat().coerceIn(-6f, 6f),
                        onValueChange = {
                            calibration = (kotlin.math.round(it * 4) / 4.0).coerceIn(-6.0, 6.0)
                        },
                        onValueChangeFinished = { viewModel.setCalibration(calibration) },
                        valueRange = -6f..6f,
                        steps = 47,
                        colors = SliderDefaults.colors(
                            thumbColor = Paper,
                            activeTrackColor = LeicaRed,
                            inactiveTrackColor = PanelSoft,
                        ),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            showCalibrationSheet = false
                            viewModel.beginMeterMeasurement()
                            ptcRecalRequest += 1
                        },
                        enabled = !isMeasuring && hasPermission,
                        shape = ControlShape,
                        border = BorderStroke(0.5.dp, PanelSoft),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Paper),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 44.dp),
                    ) {
                        Text("重新物理自测", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = {
                            showCalibrationSheet = false
                            showDigitalCalibration = true
                        },
                        shape = ControlShape,
                        border = BorderStroke(0.5.dp, PanelSoft),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Paper),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 44.dp),
                    ) {
                        Text("数码相机对照", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "校准与日志仅保存在本机",
                        color = MutedDim,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    LeicaTextAction(
                        text = "v${BuildConfig.VERSION_NAME} · Apache-2.0",
                        color = Muted,
                        onClick = {
                            showCalibrationSheet = false
                            showAboutSheet = true
                        },
                    )
                }
            }
        }
    }

    if (showDigitalCalibration) {
        DigitalCameraCalibrationDialog(
            reading = reading,
            settings = settings,
            isMeasuring = isMeasuring,
            onTriggerMeasure = {
                viewModel.beginMeterMeasurement()
                measureRequest += 1
            },
            onDismiss = { showDigitalCalibration = false },
            onSaveOffset = { offset ->
                viewModel.applySimpleDeviceCalibration(offset)
                showDigitalCalibration = false
            },
            onSaveLegacy = { convention, residual ->
                viewModel.applyIsoCalibration(convention, residual)
                showDigitalCalibration = false
            },
        )
    }
    if (showAboutSheet) {
        AboutLicenseSheet(onDismiss = { showAboutSheet = false })
    }
}

@Composable
private fun LeicaShutterTrigger(
    isMeasuring: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val infiniteTransition = rememberInfiniteTransition(label = "shutter_spin")
    val sweepAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(850, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "sweep",
    )

    Box(
        modifier = Modifier
            .size(54.dp)
            .semantics {
                contentDescription = if (isMeasuring) "测光中" else "测光"
            }
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val strokePx = 1.5.dp.toPx()
            val inset = strokePx / 2f
            drawCircle(
                color = if (isMeasuring) PanelSoft else Paper,
                radius = size.minDimension / 2f - inset,
                style = Stroke(width = strokePx),
            )
            if (isMeasuring) {
                drawArc(
                    color = LeicaRed,
                    startAngle = sweepAngle,
                    sweepAngle = 95f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = Size(size.width - strokePx, size.height - strokePx),
                    style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }
        Box(
            modifier = Modifier
                .size(42.dp)
                .background(PanelRaised, CircleShape)
                .border(0.5.dp, PanelSoft, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .background(
                        LeicaRed.copy(alpha = if (isMeasuring) 0.45f else 1f),
                        CircleShape,
                    ),
            )
        }
    }
}

@Composable
private fun MeterStatusBar(
    reading: MeterReading?,
    result: ExposureResult?,
    isMeasuring: Boolean,
    measuringStatus: String?,
    cameraError: String?,
    priority: ExposurePriority,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        when {
            cameraError != null -> Text(
                text = cameraError,
                color = Danger,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            isMeasuring -> Text(
                text = measuringStatus ?: "正在测光…",
                color = LeicaRed,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
            reading?.status == ReadingStatus.TOO_BRIGHT -> Text(
                text = "光线过强，超出传感器量程",
                color = Danger,
                style = MaterialTheme.typography.labelSmall,
            )
            reading?.status == ReadingStatus.TOO_DARK -> Text(
                text = "光线过暗，超出传感器量程",
                color = Danger,
                style = MaterialTheme.typography.labelSmall,
            )
            result == null -> Text(
                text = "对准场景 · 按快门测光",
                color = Muted,
                style = MaterialTheme.typography.labelSmall,
            )
            abs(result.deviationStops) > 0.45 -> {
                val hint = if (priority == ExposurePriority.APERTURE) "请调整光圈" else "请调整快门"
                Text(
                    text = "超出量程 ${formatCompactSigned(result.deviationStops)} EV · $hint",
                    color = LeicaRed,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                )
            }
            else -> {
                val dev = result.deviationStops
                val needleFraction = (0.5f + dev.coerceIn(-0.5, 0.5).toFloat() * 0.9f).coerceIn(0.05f, 0.95f)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { stateDescription = "曝光偏差 ${formatCompactSigned(dev)} EV" },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("−½", color = MutedDim, style = MaterialTheme.typography.labelSmall)
                    Canvas(
                        modifier = Modifier
                            .weight(1f)
                            .height(12.dp),
                    ) {
                        val cy = size.height / 2f
                        drawLine(
                            color = PanelSoft,
                            start = Offset(0f, cy),
                            end = Offset(size.width, cy),
                            strokeWidth = 1.dp.toPx(),
                        )
                        drawLine(
                            color = MutedDim,
                            start = Offset(size.width / 2f, cy - 3.dp.toPx()),
                            end = Offset(size.width / 2f, cy + 3.dp.toPx()),
                            strokeWidth = 1.dp.toPx(),
                        )
                        val nx = size.width * needleFraction
                        drawLine(
                            color = if (abs(dev) < 0.17) Paper else LeicaRed,
                            start = Offset(nx, cy - 5.dp.toPx()),
                            end = Offset(nx, cy + 5.dp.toPx()),
                            strokeWidth = 2.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }
                    Text(
                        text = "${formatCompactSigned(dev)} EV",
                        color = if (abs(dev) < 0.17) Muted else LeicaRed,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    )
                }
            }
        }
    }
}

@Composable
private fun LeicaBrightLines(
    isSpot: Boolean,
    pointX: Float,
    pointY: Float,
) {
    Canvas(Modifier.fillMaxSize()) {
        val marginX = 22.dp.toPx()
        val marginTop = 58.dp.toPx()
        val marginBottom = 22.dp.toPx()
        val cornerLen = 16.dp.toPx()
        val frameColor = Paper.copy(alpha = 0.5f)
        val frameStroke = 1.dp.toPx()

        // Top-left
        drawLine(frameColor, Offset(marginX, marginTop + cornerLen), Offset(marginX, marginTop), frameStroke)
        drawLine(frameColor, Offset(marginX, marginTop), Offset(marginX + cornerLen, marginTop), frameStroke)
        // Top-right
        drawLine(frameColor, Offset(size.width - marginX, marginTop + cornerLen), Offset(size.width - marginX, marginTop), frameStroke)
        drawLine(frameColor, Offset(size.width - marginX, marginTop), Offset(size.width - marginX - cornerLen, marginTop), frameStroke)
        // Bottom-left
        drawLine(frameColor, Offset(marginX, size.height - marginBottom - cornerLen), Offset(marginX, size.height - marginBottom), frameStroke)
        drawLine(frameColor, Offset(marginX, size.height - marginBottom), Offset(marginX + cornerLen, size.height - marginBottom), frameStroke)
        // Bottom-right
        drawLine(frameColor, Offset(size.width - marginX, size.height - marginBottom - cornerLen), Offset(size.width - marginX, size.height - marginBottom), frameStroke)
        drawLine(frameColor, Offset(size.width - marginX, size.height - marginBottom), Offset(size.width - marginX - cornerLen, size.height - marginBottom), frameStroke)

        if (isSpot) {
            val half = 18.dp.toPx()
            val tick = 6.dp.toPx()
            val cx = (size.width * pointX).coerceIn(marginX + half, size.width - marginX - half)
            val cy = (size.height * pointY).coerceIn(marginTop + half, size.height - marginBottom - half)

            drawRect(
                color = Paper.copy(alpha = 0.88f),
                topLeft = Offset(cx - half, cy - half),
                size = Size(half * 2f, half * 2f),
                style = Stroke(width = 1.dp.toPx()),
            )
            val tickStroke = 1.2.dp.toPx()
            drawLine(LeicaRed, Offset(cx, cy - half - tick), Offset(cx, cy - half), tickStroke)
            drawLine(LeicaRed, Offset(cx, cy + half), Offset(cx, cy + half + tick), tickStroke)
            drawLine(LeicaRed, Offset(cx - half - tick, cy), Offset(cx - half, cy), tickStroke)
            drawLine(LeicaRed, Offset(cx + half, cy), Offset(cx + half + tick, cy), tickStroke)
        }
    }
}

@Composable
private fun CameraPreview(
    mode: MeteringMode,
    savedPtcProfile: SavedPtcProfile?,
    viewModel: MainViewModel,
    measureRequest: Int,
    ptcRecalRequest: Int,
    exposurePointX: Float,
    exposurePointY: Float,
    onExposurePointChange: (Float, Float) -> Unit,
) {
    val context = LocalContext.current
    val fastRawProfile = remember(context) { ShotNoiseRawMeter.findPrimaryBackRawProfile(context) }
    var useFastRaw by remember(fastRawProfile) { mutableStateOf(fastRawProfile != null) }

    if (useFastRaw && fastRawProfile != null) {
        FastRawCameraPreview(
            profile = fastRawProfile,
            mode = mode,
            savedPtcProfile = savedPtcProfile,
            viewModel = viewModel,
            measureRequest = measureRequest,
            ptcRecalRequest = ptcRecalRequest,
            exposurePointX = exposurePointX,
            exposurePointY = exposurePointY,
            onExposurePointChange = onExposurePointChange,
            onFallbackToCompat = { reason ->
                MeterLogStore.append(context, "FAST_RAW_FALLBACK reason=$reason")
                useFastRaw = false
            },
        )
    } else {
        LegacyCameraXPreview(
            mode = mode,
            savedPtcProfile = savedPtcProfile,
            viewModel = viewModel,
            measureRequest = measureRequest,
            ptcRecalRequest = ptcRecalRequest,
            exposurePointX = exposurePointX,
            exposurePointY = exposurePointY,
            onExposurePointChange = onExposurePointChange,
        )
    }
}

@Composable
private fun FastRawCameraPreview(
    profile: RawHardwareProfile,
    mode: MeteringMode,
    savedPtcProfile: SavedPtcProfile?,
    viewModel: MainViewModel,
    measureRequest: Int,
    ptcRecalRequest: Int,
    exposurePointX: Float,
    exposurePointY: Float,
    onExposurePointChange: (Float, Float) -> Unit,
    onFallbackToCompat: (String) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val textureView = remember { TextureView(context) }
    val controller = remember(textureView, profile) {
        FastRawCameraController(
            context = context,
            textureView = textureView,
            profile = profile,
            onQuantumReading = { raw ->
                viewModel.acceptQuantumReading(raw) { line -> MeterLogStore.append(context, line) }
            },
            onMeasuringChange = viewModel::setMeasuring,
            onError = { err ->
                MeterLogStore.append(context, "ERROR msg=$err")
                viewModel.setCameraError(err)
            },
            onFallbackToCompat = onFallbackToCompat,
        )
    }

    DisposableEffect(lifecycleOwner, controller, textureView) {
        controller.start(mode)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    textureView.alpha = 1f
                    controller.onResume()
                }
                Lifecycle.Event.ON_PAUSE,
                Lifecycle.Event.ON_STOP,
                -> {
                    textureView.alpha = 0f
                    controller.onPause()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            textureView.alpha = 1f
            controller.onResume()
        } else {
            textureView.alpha = 0f
        }
        onDispose {
            textureView.alpha = 0f
            lifecycleOwner.lifecycle.removeObserver(observer)
            controller.stop()
        }
    }

    LaunchedEffect(mode) { controller.setMode(mode) }
    LaunchedEffect(savedPtcProfile) { controller.updateSavedPtcProfile(savedPtcProfile) }
    LaunchedEffect(Unit) { controller.setExposureLocked(false) }
    LaunchedEffect(exposurePointX, exposurePointY) {
        controller.setExposurePoint(exposurePointX, exposurePointY)
    }
    LaunchedEffect(measureRequest) {
        if (measureRequest <= 0) return@LaunchedEffect
        controller.requestMeasurement(forceRecalibratePtc = false)
    }
    LaunchedEffect(ptcRecalRequest) {
        if (ptcRecalRequest <= 0) return@LaunchedEffect
        controller.requestMeasurement(forceRecalibratePtc = true)
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { textureView }, modifier = Modifier.fillMaxSize())
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(mode) {
                    if (mode == MeteringMode.CENTER) {
                        detectTapGestures { offset ->
                            val x = (offset.x / size.width).coerceIn(0f, 1f)
                            val y = (offset.y / size.height).coerceIn(0f, 1f)
                            controller.setExposurePoint(x, y)
                            onExposurePointChange(x, y)
                        }
                    }
                },
        )
    }
}

@Composable
private fun LegacyCameraXPreview(
    mode: MeteringMode,
    savedPtcProfile: SavedPtcProfile?,
    viewModel: MainViewModel,
    measureRequest: Int,
    ptcRecalRequest: Int,
    exposurePointX: Float,
    exposurePointY: Float,
    onExposurePointChange: (Float, Float) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
        }
    }
    val controller = remember(previewView, lifecycleOwner) {
        CameraMeterController(
            context = context,
            lifecycleOwner = lifecycleOwner,
            previewView = previewView,
            onReading = { raw ->
                viewModel.acceptCameraReading(raw) { line -> MeterLogStore.append(context, line) }
            },
            onError = { err ->
                MeterLogStore.append(context, "ERROR msg=$err")
                viewModel.setCameraError(err)
            },
            onReflectiveReading = { raw ->
                viewModel.acceptReflectiveReading(raw) { line -> MeterLogStore.append(context, line) }
            },
            onQuantumReading = { raw ->
                viewModel.acceptQuantumReading(raw) { line -> MeterLogStore.append(context, line) }
            },
            onMeasuringChange = viewModel::setMeasuring,
        )
    }
    DisposableEffect(lifecycleOwner, previewView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> previewView.alpha = 1f
                Lifecycle.Event.ON_PAUSE,
                Lifecycle.Event.ON_STOP,
                -> previewView.alpha = 0f
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        previewView.alpha = if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) 1f else 0f
        onDispose {
            previewView.alpha = 0f
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
    DisposableEffect(controller) {
        onDispose { controller.stop() }
    }
    LaunchedEffect(controller) { controller.start(mode) }
    LaunchedEffect(mode) { controller.setMode(mode) }
    LaunchedEffect(savedPtcProfile) { controller.updateSavedPtcProfile(savedPtcProfile) }
    LaunchedEffect(measureRequest) {
        if (measureRequest <= 0) return@LaunchedEffect
        controller.requestQuantumOrFallbackMeasurement(forceRecalibratePtc = false)
    }
    LaunchedEffect(ptcRecalRequest) {
        if (ptcRecalRequest <= 0) return@LaunchedEffect
        controller.requestQuantumOrFallbackMeasurement(forceRecalibratePtc = true)
    }
    LaunchedEffect(Unit) { controller.setExposureLocked(false) }
    LaunchedEffect(exposurePointX, exposurePointY) {
        controller.setExposurePoint(exposurePointX, exposurePointY)
    }
    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(mode) {
                    if (mode == MeteringMode.CENTER) {
                        detectTapGestures { offset ->
                            val x = (offset.x / size.width).coerceIn(0f, 1f)
                            val y = (offset.y / size.height).coerceIn(0f, 1f)
                            controller.setExposurePoint(x, y)
                            onExposurePointChange(x, y)
                        }
                    }
                },
        )
    }
}

@Composable
private fun PermissionPanel(onRequest: () -> Unit, onSettings: () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("需要相机权限才能测光", color = Paper, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Text(
            "闪光、倒易律与胶卷备忘不受影响。",
            color = Muted,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(vertical = 10.dp),
        )
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = onRequest,
                shape = ControlShape,
                colors = ButtonDefaults.buttonColors(containerColor = Paper, contentColor = Carbon),
            ) { Text("授权相机") }
            OutlinedButton(
                onClick = onSettings,
                shape = ControlShape,
                border = BorderStroke(0.5.dp, PanelSoft),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Paper),
            ) { Text("系统设置") }
        }
    }
}

private val isoValues = listOf(25, 32, 40, 50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250, 1600, 2000, 2500, 3200, 4000, 5000, 6400)
private fun formatAperture(value: Double): String = if (value % 1.0 == 0.0) value.toInt().toString() else String.format(Locale.US, "%.1f", value)
private fun formatSigned(value: Double) = String.format(Locale.US, "%+.2f", value)
private fun formatCompactSigned(value: Double): String =
    if (abs(value) < 0.05) "±0.0" else String.format(Locale.US, "%+.1f", value)
