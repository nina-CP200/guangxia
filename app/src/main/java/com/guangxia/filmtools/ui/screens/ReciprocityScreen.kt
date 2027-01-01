package com.guangxia.filmtools.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.guangxia.filmtools.core.FilmReciprocityProfile
import com.guangxia.filmtools.core.ReciprocityCalculator
import com.guangxia.filmtools.core.ReciprocitySource
import com.guangxia.filmtools.ui.components.GuangXiaDialog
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

private val standardMeteredSeconds = listOf(1.0, 2.0, 3.0, 4.0, 6.0, 8.0, 10.0, 15.0, 20.0, 30.0, 45.0, 60.0, 90.0, 120.0, 180.0, 240.0, 300.0)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReciprocityScreen() {
    val profiles = ReciprocityCalculator.profiles
    var selectedId by rememberSaveable { mutableStateOf("kodak-portra-400") }
    var meteredTime by rememberSaveable { mutableStateOf("10") }
    var wheelIndex by rememberSaveable { mutableIntStateOf(6) } // 10s
    var customEnabled by rememberSaveable { mutableStateOf(false) }
    var customName by rememberSaveable { mutableStateOf("我的胶卷") }
    var customExponent by rememberSaveable { mutableStateOf("1.31") }
    var customOnset by rememberSaveable { mutableStateOf("1") }
    var showFilmSheet by rememberSaveable { mutableStateOf(false) }
    var showTimeDialog by rememberSaveable { mutableStateOf(false) }

    val selectedProfile = profiles.firstOrNull { it.id == selectedId } ?: profiles.first()
    val customProfile = remember(customName, customExponent, customOnset) {
        runCatching {
            ReciprocityCalculator.customProfile(
                name = customName,
                exponent = customExponent.toDouble(),
                onsetSeconds = customOnset.toDouble(),
            )
        }.getOrNull()
    }
    val activeProfile = if (customEnabled) customProfile else selectedProfile
    val inputSeconds = meteredTime.toDoubleOrNull()?.takeIf { it > 0.0 }
    val customError = if (customEnabled && customProfile == null) "请填写有效的名称、P 参数和起始秒数。" else null
    val result = if (activeProfile != null && inputSeconds != null) {
        runCatching { ReciprocityCalculator.calculate(activeProfile, inputSeconds) }.getOrNull()
    } else null

    val wheelLabels = remember { standardMeteredSeconds.map { "${it.toInt()} s" } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Carbon)
            .statusBarsPadding(),
    ) {
        // 1. Quiet Top Bar: Film Picker + Library/Custom Switch
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!customEnabled) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 40.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                        ) { showFilmSheet = true },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "${selectedProfile.manufacturer} · ${selectedProfile.name}",
                        color = Paper,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text("▾", color = Muted, style = MaterialTheme.typography.labelLarge)
                }
            } else {
                Text(
                    text = "自定义倒易律",
                    color = Paper,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
            }

            SegmentSwitch(
                options = listOf(false to "资料库", true to "自定义"),
                selected = customEnabled,
                onSelect = { customEnabled = it },
            )
        }

        HorizontalDivider(thickness = 0.5.dp, color = PanelSoft)

        // Optional inline custom parameters (clean hairline inputs)
        if (customEnabled) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = customName,
                    onValueChange = { customName = it.take(24) },
                    label = { Text("胶卷名称") },
                    singleLine = true,
                    shape = ControlShape,
                    colors = leicaFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = customExponent,
                        onValueChange = { customExponent = cleanDecimal(it) },
                        label = { Text("P 参数") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        shape = ControlShape,
                        colors = leicaFieldColors(),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = customOnset,
                        onValueChange = { customOnset = cleanDecimal(it) },
                        label = { Text("起始秒数") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        shape = ControlShape,
                        colors = leicaFieldColors(),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            HorizontalDivider(thickness = 0.5.dp, color = PanelSoft)
        }

        // 2. Monumental Corrected Exposure Readout Floating in Calm Space
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            val source = result?.source ?: activeProfile?.source ?: ReciprocitySource.REFERENCE_ONLY
            Text(
                text = "建议实际曝光 · ${source.label}",
                color = Muted,
                style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.4.sp),
            )
            Spacer(Modifier.height(14.dp))

            when {
                customError != null -> Text(
                    text = customError,
                    color = Danger,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
                result == null -> Text(
                    text = "--",
                    color = MutedDim,
                    style = MaterialTheme.typography.displayLarge.copy(fontSize = 62.sp),
                )
                result.correctedSeconds == null -> {
                    Text(
                        text = "暂无自动修正",
                        color = Paper,
                        style = MaterialTheme.typography.headlineLarge,
                    )
                    result.warning?.let {
                        Text(
                            text = it,
                            color = Danger,
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    }
                }
                else -> {
                    Text(
                        text = formatDuration(result.correctedSeconds),
                        color = Paper,
                        style = MaterialTheme.typography.displayLarge.copy(
                            fontSize = 62.sp,
                            lineHeight = 66.sp,
                            fontWeight = FontWeight.Light,
                        ),
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "测光 ${formatDuration(result.meteredSeconds)}",
                            color = Muted,
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        )
                        result.exposureStops?.let { stops ->
                            Text("·", color = MutedDim)
                            Text(
                                text = "+${formatStops(stops)} EV",
                                color = LeicaRed,
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                            )
                        }
                        result.filter?.takeIf { it != "不建议" }?.let { filter ->
                            Text("·", color = MutedDim)
                            Text(
                                text = filter,
                                color = Paper,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    result.warning?.let {
                        Text(
                            text = it,
                            color = if (it.contains("超出") || it.contains("暂无")) Danger else Muted,
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    }
                }
            }

            activeProfile?.let { profile ->
                Text(
                    text = profile.sourceNote,
                    color = MutedDim,
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 14.dp),
                )
            }
        }

        // 3. Unified Spinning Mechanical Drum Wheel for Metered Seconds + Direct Entry
        HorizontalDivider(thickness = 0.5.dp, color = PanelSoft)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("测光表原始秒数", color = Muted, style = MaterialTheme.typography.labelSmall)
            LeicaTextAction(
                text = "手动输入 (${meteredTime.ifBlank { "--" }} s)",
                color = Paper,
                onClick = { showTimeDialog = true },
            )
        }
        MechanicalDrumWheel(
            label = "原始曝光",
            roleTag = "转动选择",
            isManual = true,
            values = wheelLabels,
            selectedIndex = wheelIndex,
            onIndexChange = { idx ->
                wheelIndex = idx
                meteredTime = standardMeteredSeconds[idx].toInt().toString()
            },
            knurlSide = KnurlSide.LEFT,
            rowHeight = 42.dp,
            surfaceColor = Carbon,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
        )
    }

    // Film Database Bottom Sheet
    if (showFilmSheet) {
        ModalBottomSheet(
            onDismissRequest = { showFilmSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Panel,
            shape = InstrumentShape,
            dragHandle = null,
        ) {
            val grouped = remember(profiles) { profiles.groupBy { it.category } }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .navigationBarsPadding()
                    .padding(top = 18.dp, bottom = 12.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("选择胶卷", color = Paper, style = MaterialTheme.typography.titleMedium)
                    LeicaTextAction(text = "关闭", color = Muted, onClick = { showFilmSheet = false })
                }
                HorizontalDivider(thickness = 0.5.dp, color = PanelSoft, modifier = Modifier.padding(top = 10.dp))
                LazyColumn(modifier = Modifier.fillMaxWidth()) {
                    grouped.forEach { (category, categoryProfiles) ->
                        item(key = "cat-${category.name}") {
                            Text(
                                text = category.label,
                                color = MutedDim,
                                style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.4.sp),
                                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 6.dp),
                            )
                        }
                        items(categoryProfiles, key = { it.id }) { profile ->
                            FilmOptionRow(
                                profile = profile,
                                selected = profile.id == selectedId,
                                onClick = {
                                    selectedId = profile.id
                                    showFilmSheet = false
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    // Custom Decimal Seconds Dialog
    if (showTimeDialog) {
        var draft by remember(meteredTime) { mutableStateOf(meteredTime) }
        val draftValue = draft.toDoubleOrNull()?.takeIf { it > 0.0 }
        GuangXiaDialog(
            onDismissRequest = { showTimeDialog = false },
            title = { Text("输入测光秒数") },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = cleanDecimal(it) },
                    label = { Text("原始曝光时间（秒）") },
                    singleLine = true,
                    isError = draft.isNotEmpty() && draftValue == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    shape = ControlShape,
                    colors = leicaFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = draftValue != null,
                    onClick = {
                        meteredTime = draft
                        val v = draftValue!!
                        wheelIndex = standardMeteredSeconds.indices.minBy { abs(standardMeteredSeconds[it] - v) }
                        showTimeDialog = false
                    },
                ) { Text("确定", color = if (draftValue != null) LeicaRed else MutedDim) }
            },
            dismissButton = {
                TextButton(onClick = { showTimeDialog = false }) { Text("取消", color = Muted) }
            },
        )
    }
}

@Composable
private fun FilmOptionRow(
    profile: FilmReciprocityProfile,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = profile.name,
                color = if (selected) Paper else Paper.copy(alpha = 0.85f),
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                ),
            )
            Text(
                text = profile.manufacturer,
                color = Muted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Text(
            text = profile.source.label,
            color = if (selected) LeicaRed else Muted,
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

private fun cleanDecimal(value: String): String = value.filter { it.isDigit() || it == '.' }.let { input ->
    val dot = input.indexOf('.')
    if (dot < 0) input.take(12) else input.substring(0, dot + 1) + input.substring(dot + 1).replace(".", "").take(6)
}

private fun formatDuration(seconds: Double): String = when {
    seconds < 1.0 -> "${String.format(Locale.US, "%.2f", seconds).trimEnd('0').trimEnd('.')} s"
    seconds < 60.0 -> "${formatShortNumber(seconds)} s"
    seconds < 3600.0 -> "${(seconds / 60).toInt()}分 ${(seconds % 60).toInt()}秒"
    else -> "${(seconds / 3600).toInt()}时 ${((seconds % 3600) / 60).toInt()}分"
}

private fun formatStops(value: Double): String = String.format(Locale.US, "%.1f", value).trimEnd('0').trimEnd('.')

private fun formatShortNumber(value: Double): String = if (abs(value - value.toInt()) < 0.005) {
    value.toInt().toString()
} else {
    String.format(Locale.US, "%.1f", value).trimEnd('0').trimEnd('.')
}
