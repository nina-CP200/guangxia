package com.guangxia.filmtools.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.guangxia.filmtools.camera.AmbientLightReader
import com.guangxia.filmtools.core.ExposureCalculator
import com.guangxia.filmtools.core.ExposureInput
import com.guangxia.filmtools.core.GRAY_CARD_REFLECTANCE
import com.guangxia.filmtools.core.IsoScaleConvention
import com.guangxia.filmtools.core.MeterReading
import com.guangxia.filmtools.core.MeterReadingSource
import com.guangxia.filmtools.core.WHITE_PAPER_REFLECTANCE
import com.guangxia.filmtools.core.ambientLuxToEv100
import com.guangxia.filmtools.core.selectIsoScaleConvention
import com.guangxia.filmtools.core.targetReflectedEv100
import com.guangxia.filmtools.data.AppSettings
import com.guangxia.filmtools.ui.theme.Carbon
import com.guangxia.filmtools.ui.theme.ControlShape
import com.guangxia.filmtools.ui.theme.Danger
import com.guangxia.filmtools.ui.theme.InstrumentShape
import com.guangxia.filmtools.ui.theme.LeicaRed
import com.guangxia.filmtools.ui.theme.Muted
import com.guangxia.filmtools.ui.theme.Panel
import com.guangxia.filmtools.ui.theme.PanelSoft
import com.guangxia.filmtools.ui.theme.Paper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs

@Composable
fun DigitalCameraCalibrationDialog(
    reading: MeterReading?,
    settings: AppSettings,
    isMeasuring: Boolean = false,
    onTriggerMeasure: () -> Unit = {},
    onDismiss: () -> Unit,
    onSaveOffset: (Double) -> Unit,
    onSaveLegacy: (IsoScaleConvention, Double) -> Unit = { _, offset -> onSaveOffset(offset) },
) {
    val context = LocalContext.current
    var isoText by remember { mutableStateOf("") }
    var apertureText by remember { mutableStateOf("") }
    var shutterText by remember { mutableStateOf("") }
    var sampledEv by remember { mutableStateOf<Double?>(null) }
    var calculatedDelta by remember { mutableStateOf<Double?>(null) }
    var ambientLux by remember { mutableStateOf<Double?>(null) }
    var ambientLoading by remember { mutableStateOf(false) }
    var ambientAttempt by remember { mutableIntStateOf(0) }
    var targetReflectance by remember { mutableStateOf(GRAY_CARD_REFLECTANCE) }

    LaunchedEffect(ambientAttempt) {
        if (ambientAttempt <= 0) return@LaunchedEffect
        ambientLoading = true
        ambientLux = withContext(Dispatchers.IO) { AmbientLightReader(context).readLux() }
        ambientLoading = false
    }

    val iso = ExposureInput.parseIso(isoText)
    val aperture = ExposureInput.parseAperture(apertureText)
    val shutter = ExposureInput.parseShutterSeconds(shutterText)
    val referenceEv = if (iso != null && aperture != null && shutter != null) {
        ExposureCalculator.ev100(aperture, shutter, iso)
    } else {
        null
    }
    val liveEv = reading?.baseEv100?.takeIf { it.isFinite() }
    val isQuantumMode = reading?.source == MeterReadingSource.QUANTUM_RAW || settings.ptcProfile != null

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = InstrumentShape,
            color = Panel,
            border = BorderStroke(0.5.dp, PanelSoft),
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
        ) {
            Column(
                Modifier
                    .heightIn(max = 580.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("数码相机 / 测光表对照", color = Paper, style = MaterialTheme.typography.headlineMedium)
                Text(
                    "对准同一面光线均匀的墙或灰卡，填入参考设备的 ISO、光圈与快门，再点“立即测光”即可计算偏移。",
                    color = Muted,
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "当前微调：${formatSigned(settings.evCalibration)} 档",
                    color = Muted,
                    style = MaterialTheme.typography.bodySmall,
                )

                HorizontalDivider(thickness = 0.5.dp, color = PanelSoft)

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CalibrationField(
                        label = "参考 ISO",
                        value = isoText,
                        onValueChange = {
                            isoText = it.filter(Char::isDigit).take(5)
                            calculatedDelta = null
                        },
                        keyboardType = KeyboardType.Number,
                        modifier = Modifier.weight(1f),
                    )
                    CalibrationField(
                        label = "参考光圈",
                        value = apertureText,
                        onValueChange = {
                            apertureText = it.filter { c -> c.isDigit() || c == '.' }.take(4)
                            calculatedDelta = null
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
                CalibrationField(
                    label = "参考快门（如 1/60、1/8）",
                    value = shutterText,
                    onValueChange = {
                        shutterText = it.filter { c -> c.isDigit() || c == '/' || c == '.' }.take(8)
                        calculatedDelta = null
                    },
                )
                referenceEv?.let {
                    Text("参考 EV100：${formatEv(it)}", color = Paper, style = MaterialTheme.typography.titleMedium)
                }

                HorizontalDivider(thickness = 0.5.dp, color = PanelSoft)

                Text(
                    if (liveEv != null) "手机原始 EV100：${formatEv(liveEv)}" else "尚未获取手机读数",
                    color = if (liveEv != null) Paper else Muted,
                    style = MaterialTheme.typography.titleMedium,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onTriggerMeasure,
                        enabled = !isMeasuring,
                        shape = ControlShape,
                        border = BorderStroke(0.5.dp, PanelSoft),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Paper),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (isMeasuring) "测光中…" else "立即测光")
                    }
                    OutlinedButton(
                        onClick = {
                            sampledEv = liveEv
                            calculatedDelta = null
                        },
                        enabled = liveEv != null && !isMeasuring,
                        shape = ControlShape,
                        border = BorderStroke(0.5.dp, PanelSoft),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Paper),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("锁定当前")
                    }
                }
                sampledEv?.let {
                    Text("已锁定手机读数：${formatEv(it)}", color = Muted, style = MaterialTheme.typography.bodySmall)
                }

                Button(
                    onClick = {
                        val ref = referenceEv
                        val phone = sampledEv ?: liveEv
                        if (ref != null && phone != null) {
                            sampledEv = phone
                            calculatedDelta = ref - phone
                        }
                    },
                    enabled = referenceEv != null && (sampledEv != null || liveEv != null),
                    shape = ControlShape,
                    colors = ButtonDefaults.buttonColors(containerColor = Paper, contentColor = Carbon),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("计算微调量")
                }

                calculatedDelta?.let { delta ->
                    Text(
                        "建议微调：${formatSigned(delta)} 档",
                        color = LeicaRed,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (abs(delta) > 1.5) {
                        Text(
                            "差值超过 1.5 档，请确认两台设备测的是同一处均匀画面；仍可保存。",
                            color = Danger,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }

                HorizontalDivider(thickness = 0.5.dp, color = PanelSoft)

                Text("环境光传感器参考（可选）", color = Paper, style = MaterialTheme.typography.labelLarge)
                when {
                    ambientLoading -> Text("读取环境光传感器…", color = Muted, style = MaterialTheme.typography.bodySmall)
                    ambientLux != null -> {
                        val lux = ambientLux!!
                        val incident = ambientLuxToEv100(lux)
                        Text("当前环境光：${formatLux(lux)} lux", color = Muted, style = MaterialTheme.typography.bodySmall)
                        Text(
                            "按${if (targetReflectance == GRAY_CARD_REFLECTANCE) "灰卡" else "白纸"}估算反射 EV100 ≈ " +
                                formatEv(targetReflectedEv100(incident, targetReflectance)),
                            color = Muted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        SegmentSwitch(
                            options = listOf(GRAY_CARD_REFLECTANCE to "灰卡", WHITE_PAPER_REFLECTANCE to "白纸"),
                            selected = targetReflectance,
                            onSelect = { targetReflectance = it },
                        )
                    }
                    ambientAttempt > 0 -> Text(
                        "这台手机读不到环境光，不影响校准。",
                        color = Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                TextButton(onClick = { ambientAttempt++ }) {
                    Text("读取环境光参考", color = Muted)
                }

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss) { Text("取消", color = Muted) }
                    Button(
                        onClick = {
                            val delta = calculatedDelta ?: return@Button
                            if (isQuantumMode) {
                                onSaveOffset(delta)
                            } else {
                                val sel = selectIsoScaleConvention(delta)
                                onSaveLegacy(sel.convention, sel.residualStops)
                            }
                        },
                        enabled = calculatedDelta != null,
                        shape = ControlShape,
                        colors = ButtonDefaults.buttonColors(containerColor = LeicaRed, contentColor = Paper),
                    ) {
                        Text("保存微调")
                    }
                }
            }
        }
    }
}

@Composable
private fun CalibrationField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Decimal,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        shape = ControlShape,
        colors = leicaFieldColors(),
        modifier = modifier,
    )
}

private fun formatEv(value: Double): String = String.format(Locale.US, "%.2f", value)
private fun formatSigned(value: Double) = String.format(Locale.US, "%+.2f", value)
private fun formatLux(value: Double): String =
    if (value >= 100.0) String.format(Locale.US, "%.0f", value) else String.format(Locale.US, "%.1f", value)
