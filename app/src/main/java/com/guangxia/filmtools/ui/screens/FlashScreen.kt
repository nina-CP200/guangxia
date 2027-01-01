package com.guangxia.filmtools.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.guangxia.filmtools.core.DistanceUnit
import com.guangxia.filmtools.core.ExposureCalculator
import com.guangxia.filmtools.core.FlashCalculator
import com.guangxia.filmtools.core.FlashPower
import com.guangxia.filmtools.core.FlashPowerSettings
import com.guangxia.filmtools.ui.components.KnurlSide
import com.guangxia.filmtools.ui.components.LeicaTextAction
import com.guangxia.filmtools.ui.components.MechanicalDrumWheel
import com.guangxia.filmtools.ui.components.SegmentSwitch
import com.guangxia.filmtools.ui.components.leicaFieldColors
import com.guangxia.filmtools.ui.theme.Carbon
import com.guangxia.filmtools.ui.theme.ControlShape
import com.guangxia.filmtools.ui.theme.Danger
import com.guangxia.filmtools.ui.theme.InstrumentShape
import com.guangxia.filmtools.ui.theme.LeicaRed
import com.guangxia.filmtools.ui.theme.Muted
import com.guangxia.filmtools.ui.theme.MutedDim
import com.guangxia.filmtools.ui.theme.Panel
import com.guangxia.filmtools.ui.theme.PanelSoft
import com.guangxia.filmtools.ui.theme.Paper
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlashScreen(unit: DistanceUnit, onUnitChange: (DistanceUnit) -> Unit) {
    val haptics = LocalHapticFeedback.current
    var guideNumber by rememberSaveable { mutableStateOf("40") }
    var iso by rememberSaveable { mutableStateOf("100") }
    var guideLocked by rememberSaveable { mutableStateOf(true) }
    var isoLocked by rememberSaveable { mutableStateOf(true) }
    var apertureIndex by rememberSaveable { mutableIntStateOf(ExposureCalculator.apertures.indexOf(8.0)) }
    var distanceTenthMeter by rememberSaveable { mutableIntStateOf(35) } // 3.5 m
    var powerStepTenths by rememberSaveable { mutableIntStateOf(3) }
    var powerIndex by rememberSaveable { mutableIntStateOf(0) }
    var controlSource by rememberSaveable { mutableStateOf(FlashControlSource.PARAMETERS) }
    var showEquipmentSheet by rememberSaveable { mutableStateOf(false) }

    val powerStep = powerStepTenths / 10.0
    val powerOptions = remember(powerStepTenths) { FlashPowerSettings.options(powerStep) }
    val safePowerIndex = powerIndex.coerceIn(0, powerOptions.lastIndex)
    val selectedPower = powerOptions[safePowerIndex]
    val safeApertureIndex = apertureIndex.coerceIn(0, ExposureCalculator.apertures.lastIndex)
    val aperture = ExposureCalculator.apertures[safeApertureIndex]
    val distanceMeters = distanceTenthMeter.coerceAtLeast(1) / 10.0
    val distance = FlashCalculator.convertDistance(distanceMeters, DistanceUnit.METERS, unit)
    val fullPowerGuideNumber = guideNumber.toDoubleOrNull()
    val shootingIso = iso.toDoubleOrNull()
    val paramsValid = fullPowerGuideNumber != null && shootingIso != null && fullPowerGuideNumber > 0.0 && shootingIso > 0.0

    val requiredPowerRatio = if (paramsValid) {
        FlashCalculator.powerRatioFor(fullPowerGuideNumber!!, aperture, distance, shootingIso!!)
    } else null
    val powerDrivenAperture = if (paramsValid) {
        FlashCalculator.apertureForPower(fullPowerGuideNumber!!, selectedPower.ratio, distance, shootingIso!!)
    } else null

    val rangeWarning = when {
        !paramsValid -> "GN 或 ISO 无效，无法计算"
        controlSource == FlashControlSource.PARAMETERS -> when {
            requiredPowerRatio != null && requiredPowerRatio > powerOptions.first().ratio -> "所需功率高于 1/1"
            requiredPowerRatio != null && requiredPowerRatio < powerOptions.last().ratio -> "所需功率低于 1/256"
            else -> null
        }
        else -> when {
            powerDrivenAperture != null && powerDrivenAperture < ExposureCalculator.apertures.first() -> "所需光圈小于 f/1"
            powerDrivenAperture != null && powerDrivenAperture > ExposureCalculator.apertures.last() -> "所需光圈大于 f/32"
            else -> null
        }
    }

    LaunchedEffect(fullPowerGuideNumber, shootingIso, safeApertureIndex, distance, powerStepTenths, safePowerIndex, controlSource) {
        if (!paramsValid) return@LaunchedEffect
        if (controlSource == FlashControlSource.PARAMETERS) {
            val requiredRatio = FlashCalculator.powerRatioFor(fullPowerGuideNumber!!, aperture, distance, shootingIso!!)
            val target = FlashCalculator.closestPowerIndex(powerOptions.map(FlashPower::ratio), requiredRatio)
            if (powerIndex != target) powerIndex = target
        } else {
            val exactAperture = FlashCalculator.apertureForPower(fullPowerGuideNumber!!, selectedPower.ratio, distance, shootingIso!!)
            val target = ExposureCalculator.apertures.indices.minBy { idx ->
                abs(ln(ExposureCalculator.apertures[idx] / exactAperture.coerceAtLeast(1e-4)))
            }
            if (apertureIndex != target) apertureIndex = target
        }
    }

    fun changeUnit(newUnit: DistanceUnit) {
        if (newUnit == unit) return
        guideNumber.toDoubleOrNull()?.let {
            guideNumber = formatInput(FlashCalculator.convertDistance(it, unit, newUnit))
        }
        onUnitChange(newUnit)
    }

    val powerLabels = remember(powerOptions) { powerOptions.map(FlashPowerSettings::displayLabel) }
    val apertureLabels = remember { ExposureCalculator.apertures.map { "f/${formatInput(it)}" } }
    val isPowerManual = controlSource == FlashControlSource.POWER

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Carbon)
            .statusBarsPadding(),
    ) {
        // 1. Quiet Top Header + Equipment Constants Trigger
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .heightIn(min = 40.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                    ) { showEquipmentSheet = true },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "GN ${guideNumber.ifBlank { "--" }} · ISO ${iso.ifBlank { "--" }}",
                    color = Paper,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 13.sp,
                        fontFeatureSettings = "tnum",
                    ),
                )
                Icon(
                    imageVector = if (guideLocked && isoLocked) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                    contentDescription = "编辑闪光指数与 ISO",
                    tint = if (guideLocked && isoLocked) Muted else LeicaRed,
                    modifier = Modifier.size(12.dp),
                )
            }

            SegmentSwitch(
                options = listOf(DistanceUnit.METERS to "m", DistanceUnit.FEET to "ft"),
                selected = unit,
                onSelect = ::changeUnit,
            )
        }

        HorizontalDivider(thickness = 0.5.dp, color = PanelSoft)

        // 2. Spacious Distance Control Zone
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = "主体距离",
                color = Muted,
                style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.6.sp),
            )
            Spacer(Modifier.height(14.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .border(BorderStroke(0.5.dp, PanelSoft), CircleShape)
                        .clickable(role = Role.Button) {
                            distanceTenthMeter = (distanceTenthMeter - 1).coerceAtLeast(1)
                            controlSource = FlashControlSource.PARAMETERS
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Remove, contentDescription = "距离减 0.1 米", tint = Paper, modifier = Modifier.size(18.dp))
                }

                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = formatInput(distance),
                        color = Paper,
                        style = MaterialTheme.typography.displayLarge.copy(
                            fontSize = 52.sp,
                            fontWeight = FontWeight.Light,
                        ),
                    )
                    Text(
                        text = if (unit == DistanceUnit.METERS) " m" else " ft",
                        color = Muted,
                        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Light),
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }

                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .border(BorderStroke(0.5.dp, PanelSoft), CircleShape)
                        .clickable(role = Role.Button) {
                            distanceTenthMeter = (distanceTenthMeter + 1).coerceAtMost(1000)
                            controlSource = FlashControlSource.PARAMETERS
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "距离加 0.1 米", tint = Paper, modifier = Modifier.size(18.dp))
                }
            }

            Spacer(Modifier.height(16.dp))

            // Quick coarse distance step pills (quiet text only)
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                listOf(-5 to "−0.5", 5 to "+0.5", 10 to "+1.0").forEach { (delta, label) ->
                    LeicaTextAction(
                        text = "$label m",
                        color = Muted,
                        onClick = {
                            distanceTenthMeter = (distanceTenthMeter + delta).coerceIn(1, 1000)
                            controlSource = FlashControlSource.PARAMETERS
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        },
                    )
                }
            }
        }

        // 3. Step Precision Row + Dual Linked Spinning Drums (Power <-> Aperture)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "功率步长",
                color = Muted,
                style = MaterialTheme.typography.labelSmall,
            )
            SegmentSwitch(
                options = listOf(1 to "0.1 EV", 3 to "0.3 EV"),
                selected = powerStepTenths,
                onSelect = { step ->
                    val previousRatio = selectedPower.ratio
                    val nextOptions = FlashPowerSettings.options(step / 10.0)
                    powerStepTenths = step
                    powerIndex = FlashCalculator.closestPowerIndex(nextOptions.map(FlashPower::ratio), previousRatio)
                },
            )
        }

        HorizontalDivider(thickness = 0.5.dp, color = PanelSoft)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MechanicalDrumWheel(
                label = "闪光功率",
                roleTag = if (isPowerManual) "手动" else "自动",
                isManual = isPowerManual,
                values = powerLabels,
                selectedIndex = safePowerIndex,
                onIndexChange = { idx ->
                    powerIndex = idx
                    controlSource = FlashControlSource.POWER
                },
                onHeaderClick = { controlSource = FlashControlSource.POWER },
                knurlSide = KnurlSide.LEFT,
                rowHeight = 42.dp,
                surfaceColor = Carbon,
                modifier = Modifier.weight(1f),
            )

            Box(
                modifier = Modifier
                    .width(0.5.dp)
                    .height(96.dp)
                    .background(PanelSoft),
            )

            MechanicalDrumWheel(
                label = "光圈",
                roleTag = if (!isPowerManual) "手动" else "自动",
                isManual = !isPowerManual,
                values = apertureLabels,
                selectedIndex = safeApertureIndex,
                onIndexChange = { idx ->
                    apertureIndex = idx
                    controlSource = FlashControlSource.PARAMETERS
                },
                onHeaderClick = { controlSource = FlashControlSource.PARAMETERS },
                knurlSide = KnurlSide.RIGHT,
                rowHeight = 42.dp,
                surfaceColor = Carbon,
                modifier = Modifier.weight(1f),
            )
        }

        // 4. Clean Bottom Telemetry / Range Warning
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .padding(horizontal = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (rangeWarning != null) {
                Text(
                    text = rangeWarning,
                    color = Danger,
                    style = MaterialTheme.typography.labelSmall,
                )
            } else {
                Text(
                    text = "−${FlashPowerSettings.displayEv(selectedPower.stopsBelowFull)} EV · 直闪基准",
                    color = Muted,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                )
            }
        }
    }

    // Equipment GN & ISO Sheet (Lockable to prevent accidental field edits)
    if (showEquipmentSheet) {
        ModalBottomSheet(
            onDismissRequest = { showEquipmentSheet = false },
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
                    Text("闪光灯与感光度", color = Paper, style = MaterialTheme.typography.titleMedium)
                    LeicaTextAction(text = "完成", onClick = { showEquipmentSheet = false })
                }
                HorizontalDivider(thickness = 0.5.dp, color = PanelSoft)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FlashFieldInput(
                        label = "全功率 GN (${if (unit == DistanceUnit.METERS) "m" else "ft"})",
                        value = guideNumber,
                        onValueChange = { guideNumber = it },
                        locked = guideLocked,
                        onLockToggle = { guideLocked = !guideLocked },
                        modifier = Modifier.weight(1f),
                    )
                    FlashFieldInput(
                        label = "拍摄 ISO",
                        value = iso,
                        onValueChange = { iso = it },
                        locked = isoLocked,
                        onLockToggle = { isoLocked = !isoLocked },
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    text = "默认锁定以防拍摄现场误改。先点锁图标解锁后输入。",
                    color = MutedDim,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

private enum class FlashControlSource { PARAMETERS, POWER }

@Composable
private fun FlashFieldInput(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    locked: Boolean,
    onLockToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { input ->
            if (input.length <= 10) onValueChange(input.filter { it.isDigit() || it == '.' })
        },
        label = { Text(label) },
        singleLine = true,
        readOnly = locked,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        trailingIcon = {
            IconButton(onClick = onLockToggle) {
                Icon(
                    imageVector = if (locked) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                    contentDescription = if (locked) "解锁 $label" else "锁定 $label",
                    tint = if (locked) Muted else LeicaRed,
                    modifier = Modifier.size(18.dp),
                )
            }
        },
        shape = ControlShape,
        colors = leicaFieldColors(),
        modifier = modifier,
    )
}

private fun formatInput(value: Double): String =
    if (abs(value - value.toInt()) < 0.005) {
        value.toInt().toString()
    } else {
        String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
    }
