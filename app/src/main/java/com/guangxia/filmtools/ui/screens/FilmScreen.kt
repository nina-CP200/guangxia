package com.guangxia.filmtools.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.guangxia.filmtools.BuildConfig
import com.guangxia.filmtools.data.CameraEntity
import com.guangxia.filmtools.data.CameraWithRolls
import com.guangxia.filmtools.data.FilmRollEntity
import com.guangxia.filmtools.ui.MainViewModel
import com.guangxia.filmtools.ui.components.AboutLicenseSheet
import com.guangxia.filmtools.ui.components.GuangXiaDialog
import com.guangxia.filmtools.ui.components.LeicaTextAction
import com.guangxia.filmtools.ui.components.leicaFieldColors
import com.guangxia.filmtools.ui.theme.Carbon
import com.guangxia.filmtools.ui.theme.ControlShape
import com.guangxia.filmtools.ui.theme.Danger
import com.guangxia.filmtools.ui.theme.LeicaRed
import com.guangxia.filmtools.ui.theme.Muted
import com.guangxia.filmtools.ui.theme.MutedDim
import com.guangxia.filmtools.ui.theme.Panel
import com.guangxia.filmtools.ui.theme.PanelSoft
import com.guangxia.filmtools.ui.theme.Paper
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit

@Composable
fun FilmScreen(cameras: List<CameraWithRolls>, viewModel: MainViewModel) {
    var showNewCamera by rememberSaveable { mutableStateOf(false) }
    var editingCamera by remember { mutableStateOf<CameraEntity?>(null) }
    var deletingCamera by remember { mutableStateOf<CameraEntity?>(null) }
    var loadingFor by remember { mutableStateOf<CameraWithRolls?>(null) }
    var editingFilm by remember { mutableStateOf<FilmRollEntity?>(null) }
    var unloadingFilm by remember { mutableStateOf<FilmRollEntity?>(null) }
    var expandedCameraId by rememberSaveable { mutableLongStateOf(-1L) }
    var showAbout by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val loadedCount = remember(cameras) { cameras.count { it.currentRoll != null } }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Carbon)
            .statusBarsPadding(),
    ) {
        Column(Modifier.fillMaxSize()) {
            // Quiet Leica Top Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "胶卷",
                        color = Paper,
                        style = MaterialTheme.typography.headlineLarge,
                    )
                    if (cameras.isNotEmpty()) {
                        Text(
                            text = "$loadedCount / ${cameras.size} 在机",
                            color = Muted,
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    LeicaTextAction(
                        text = "关于",
                        color = Muted,
                        onClick = { showAbout = true },
                    )
                    LeicaTextAction(
                        text = "+ 添加相机",
                        color = LeicaRed,
                        onClick = { showNewCamera = true },
                    )
                }
            }

            HorizontalDivider(thickness = 0.5.dp, color = PanelSoft)

            if (cameras.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "还没有相机",
                        color = Paper,
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    Text(
                        text = "先建立一台机身档案，再记下当前装入的胶卷。",
                        color = Muted,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Spacer(Modifier.height(22.dp))
                    Button(
                        onClick = { showNewCamera = true },
                        shape = ControlShape,
                        colors = ButtonDefaults.buttonColors(containerColor = Paper, contentColor = Carbon),
                    ) {
                        Text("添加第一台相机")
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 32.dp),
                ) {
                    items(cameras, key = { it.camera.id }) { item ->
                        CameraEditorialRow(
                            item = item,
                            expanded = expandedCameraId == item.camera.id,
                            onToggleHistory = {
                                expandedCameraId = if (expandedCameraId == item.camera.id) -1L else item.camera.id
                            },
                            onLoad = { loadingFor = item },
                            onUnload = { unloadingFilm = item.currentRoll },
                            onEditCamera = { editingCamera = item.camera },
                            onDeleteCamera = { deletingCamera = item.camera },
                            onEditFilm = { editingFilm = it },
                        )
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = PanelSoft,
                            modifier = Modifier.padding(horizontal = 20.dp),
                        )
                    }
                    item(key = "license-footer") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { showAbout = true }
                                .padding(vertical = 22.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "光匣 v${BuildConfig.VERSION_NAME} · Apache-2.0 开源许可",
                                color = MutedDim,
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            )
                        }
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(16.dp),
        )
    }

    if (showNewCamera) {
        CameraDialog(null, onDismiss = { showNewCamera = false }) { name, model ->
            viewModel.addCamera(name, model)
            showNewCamera = false
        }
    }
    editingCamera?.let { camera ->
        CameraDialog(camera, onDismiss = { editingCamera = null }) { name, model ->
            viewModel.updateCamera(camera.copy(name = name, model = model))
            editingCamera = null
        }
    }
    deletingCamera?.let { camera ->
        GuangXiaDialog(
            onDismissRequest = { deletingCamera = null },
            title = { Text("删除 ${camera.name}？") },
            text = { Text("这会同时删除该相机的当前胶卷与全部历史记录，无法撤销。", color = Muted) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteCamera(camera)
                        deletingCamera = null
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = Danger),
                ) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { deletingCamera = null }) { Text("取消", color = Muted) }
            },
        )
    }
    loadingFor?.let { target ->
        FilmDialog(target.camera.id, null, onDismiss = { loadingFor = null }) { film ->
            viewModel.loadFilm(film) { scope.launch { snackbar.showSnackbar(it) } }
            loadingFor = null
        }
    }
    editingFilm?.let { film ->
        FilmDialog(film.cameraId, film, onDismiss = { editingFilm = null }) { updated ->
            viewModel.updateFilm(updated)
            editingFilm = null
        }
    }
    unloadingFilm?.let { film ->
        UnloadDialog(film, onDismiss = { unloadingFilm = null }) { epochDay ->
            viewModel.unloadFilm(film, epochDay)
            unloadingFilm = null
        }
    }
    if (showAbout) {
        AboutLicenseSheet(onDismiss = { showAbout = false })
    }
}

@Composable
private fun CameraEditorialRow(
    item: CameraWithRolls,
    expanded: Boolean,
    onToggleHistory: () -> Unit,
    onLoad: () -> Unit,
    onUnload: () -> Unit,
    onEditCamera: () -> Unit,
    onDeleteCamera: () -> Unit,
    onEditFilm: (FilmRollEntity) -> Unit,
) {
    val current = item.currentRoll
    val history = remember(item.rolls) { item.history.filter { it.unloadedEpochDay != null } }
    var menuExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 20.dp),
    ) {
        // Engraved camera title + quiet overflow menu (no exposed destructive red button!)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = item.camera.name.uppercase(),
                    color = Muted,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 11.sp,
                        letterSpacing = 1.6.sp,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.camera.model.isNotBlank()) {
                    Text(
                        text = "· ${item.camera.model}",
                        color = MutedDim,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreHoriz,
                        contentDescription = "相机操作",
                        tint = Muted,
                        modifier = Modifier.size(18.dp),
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = Panel,
                    border = BorderStroke(0.5.dp, PanelSoft),
                ) {
                    DropdownMenuItem(
                        text = { Text("编辑相机", color = Paper) },
                        onClick = {
                            menuExpanded = false
                            onEditCamera()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("删除相机", color = Danger) },
                        onClick = {
                            menuExpanded = false
                            onDeleteCamera()
                        },
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        if (current == null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "空仓",
                    color = MutedDim,
                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Light),
                )
                LeicaTextAction(
                    text = "+ 装入胶卷",
                    color = LeicaRed,
                    onClick = onLoad,
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    text = current.filmType,
                    color = Paper,
                    style = MaterialTheme.typography.headlineLarge.copy(
                        fontSize = 23.sp,
                        fontWeight = FontWeight.Light,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp),
                )
                Text(
                    text = "ISO ${current.iso}",
                    color = Muted,
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Light,
                        fontFeatureSettings = "tnum",
                    ),
                )
            }

            Spacer(Modifier.height(6.dp))

            Text(
                text = buildString {
                    append("装卷 ${formatDate(current.loadedEpochDay)} · 已 ${daysLoaded(current.loadedEpochDay)} 天")
                    if (current.notes.isNotBlank()) append(" · ${current.notes}")
                },
                color = Muted,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .heightIn(min = 36.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onToggleHistory,
                        ),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = if (expanded) "收起历史 (${history.size})" else "历史记录 (${history.size})",
                        color = MutedDim,
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    LeicaTextAction(
                        text = "编辑",
                        color = Muted,
                        onClick = { onEditFilm(current) },
                    )
                    LeicaTextAction(
                        text = "标记卸卷",
                        color = LeicaRed,
                        onClick = onUnload,
                    )
                }
            }
        }

        // Empty camera can still inspect history if rolls exist
        if (current == null && history.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .heightIn(min = 32.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onToggleHistory,
                    ),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = if (expanded) "收起历史 (${history.size})" else "历史记录 (${history.size})",
                    color = MutedDim,
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                )
            }
        }

        AnimatedVisibility(expanded) {
            Column(modifier = Modifier.padding(top = 10.dp)) {
                HorizontalDivider(thickness = 0.5.dp, color = PanelSoft)
                if (history.isEmpty()) {
                    Text(
                        text = "暂无已卸胶卷",
                        color = MutedDim,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                }
                history.forEach { film ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "${film.filmType} · ISO ${film.iso}",
                                color = Paper.copy(alpha = 0.85f),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = "${formatDate(film.loadedEpochDay)} — ${film.unloadedEpochDay?.let(::formatDate)}",
                                color = MutedDim,
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                            )
                        }
                        IconButton(onClick = { onEditFilm(film) }) {
                            Icon(
                                imageVector = Icons.Rounded.Edit,
                                contentDescription = "编辑胶卷记录",
                                tint = Muted,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CameraDialog(existing: CameraEntity?, onDismiss: () -> Unit, onConfirm: (String, String) -> Unit) {
    var name by rememberSaveable(existing?.id) { mutableStateOf(existing?.name ?: "") }
    var model by rememberSaveable(existing?.id) { mutableStateOf(existing?.model ?: "") }
    GuangXiaDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "添加相机" else "编辑相机") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(30) },
                    label = { Text("卡片名称 *") },
                    singleLine = true,
                    shape = ControlShape,
                    colors = leicaFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it.take(40) },
                    label = { Text("品牌 / 型号") },
                    singleLine = true,
                    shape = ControlShape,
                    colors = leicaFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name.trim(), model.trim()) },
                enabled = name.isNotBlank(),
            ) { Text("保存", color = if (name.isNotBlank()) LeicaRed else MutedDim) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消", color = Muted) } },
    )
}

@Composable
private fun FilmDialog(cameraId: Long, existing: FilmRollEntity?, onDismiss: () -> Unit, onConfirm: (FilmRollEntity) -> Unit) {
    var filmType by rememberSaveable(existing?.id) { mutableStateOf(existing?.filmType ?: "") }
    var iso by rememberSaveable(existing?.id) { mutableStateOf(existing?.iso?.toString() ?: "400") }
    var loadedDate by rememberSaveable(existing?.id) { mutableStateOf(existing?.loadedEpochDay?.let(::formatIsoDate) ?: LocalDate.now().toString()) }
    var unloadedDate by rememberSaveable(existing?.id) { mutableStateOf(existing?.unloadedEpochDay?.let(::formatIsoDate) ?: "") }
    var notes by rememberSaveable(existing?.id) { mutableStateOf(existing?.notes ?: "") }
    val epochDay = parseEpochDay(loadedDate)
    val unloadedEpochDay = if (existing?.unloadedEpochDay == null) null else parseEpochDay(unloadedDate)
    val isoValue = iso.toIntOrNull()
    val unloadValid = existing?.unloadedEpochDay == null || (unloadedEpochDay != null && epochDay != null && unloadedEpochDay >= epochDay)
    val valid = filmType.isNotBlank() && isoValue != null && isoValue in 1..25600 && epochDay != null && unloadValid
    GuangXiaDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "装入胶卷" else "编辑胶卷") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = filmType,
                    onValueChange = { filmType = it.take(50) },
                    label = { Text("胶卷类型 *") },
                    placeholder = { Text("例如 Kodak Portra 400") },
                    singleLine = true,
                    shape = ControlShape,
                    colors = leicaFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = iso,
                    onValueChange = { iso = it.filter(Char::isDigit).take(5) },
                    label = { Text("ISO *") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = iso.isNotBlank() && (isoValue == null || isoValue !in 1..25600),
                    shape = ControlShape,
                    colors = leicaFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = loadedDate,
                    onValueChange = { loadedDate = it.take(10) },
                    label = { Text("安装日期 *") },
                    supportingText = { Text("YYYY-MM-DD") },
                    singleLine = true,
                    isError = loadedDate.isNotBlank() && epochDay == null,
                    shape = ControlShape,
                    colors = leicaFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (existing?.unloadedEpochDay != null) {
                    OutlinedTextField(
                        value = unloadedDate,
                        onValueChange = { unloadedDate = it.take(10) },
                        label = { Text("卸卷日期 *") },
                        supportingText = {
                            Text(if (unloadedEpochDay != null && epochDay != null && unloadedEpochDay < epochDay) "不能早于安装日期" else "YYYY-MM-DD")
                        },
                        singleLine = true,
                        isError = !unloadValid,
                        shape = ControlShape,
                        colors = leicaFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it.take(200) },
                    label = { Text("备注") },
                    minLines = 2,
                    maxLines = 4,
                    shape = ControlShape,
                    colors = leicaFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(FilmRollEntity(existing?.id ?: 0, cameraId, filmType.trim(), isoValue!!, epochDay!!, unloadedEpochDay, notes.trim()))
                },
                enabled = valid,
            ) { Text("保存", color = if (valid) LeicaRed else MutedDim) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消", color = Muted) } },
    )
}

@Composable
private fun UnloadDialog(film: FilmRollEntity, onDismiss: () -> Unit, onConfirm: (Long) -> Unit) {
    var date by rememberSaveable(film.id) { mutableStateOf(LocalDate.now().toString()) }
    val epochDay = parseEpochDay(date)
    val valid = epochDay != null && epochDay >= film.loadedEpochDay
    GuangXiaDialog(
        onDismissRequest = onDismiss,
        title = { Text("卸下 ${film.filmType}") },
        text = {
            Column {
                Text("记录会移入该相机的胶卷历史。", color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 10.dp))
                OutlinedTextField(
                    value = date,
                    onValueChange = { date = it.take(10) },
                    label = { Text("卸卷日期") },
                    supportingText = { Text(if (epochDay != null && epochDay < film.loadedEpochDay) "不能早于安装日期" else "YYYY-MM-DD") },
                    isError = !valid,
                    singleLine = true,
                    shape = ControlShape,
                    colors = leicaFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(epochDay!!) }, enabled = valid) {
                Text("确认卸卷", color = if (valid) LeicaRed else MutedDim)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消", color = Muted) } },
    )
}

private val displayDateFormatter = DateTimeFormatter.ofPattern("yyyy.MM.dd")
private fun formatDate(epochDay: Long): String = LocalDate.ofEpochDay(epochDay).format(displayDateFormatter)
private fun formatIsoDate(epochDay: Long): String = LocalDate.ofEpochDay(epochDay).toString()
private fun parseEpochDay(value: String): Long? = try { LocalDate.parse(value).toEpochDay() } catch (_: DateTimeParseException) { null }
private fun daysLoaded(epochDay: Long): Long = ChronoUnit.DAYS.between(LocalDate.ofEpochDay(epochDay), LocalDate.now()).coerceAtLeast(0)
