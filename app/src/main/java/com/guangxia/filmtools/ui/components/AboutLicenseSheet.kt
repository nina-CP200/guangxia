package com.guangxia.filmtools.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.guangxia.filmtools.BuildConfig
import com.guangxia.filmtools.ui.theme.Carbon
import com.guangxia.filmtools.ui.theme.ControlShape
import com.guangxia.filmtools.ui.theme.InstrumentShape
import com.guangxia.filmtools.ui.theme.LeicaRed
import com.guangxia.filmtools.ui.theme.Muted
import com.guangxia.filmtools.ui.theme.MutedDim
import com.guangxia.filmtools.ui.theme.Panel
import com.guangxia.filmtools.ui.theme.PanelSoft
import com.guangxia.filmtools.ui.theme.Paper

private data class ThirdPartyNotice(
    val name: String,
    val copyright: String,
    val license: String,
)

private val thirdPartyNotices = listOf(
    ThirdPartyNotice(
        name = "Kotlin & kotlinx.coroutines",
        copyright = "JetBrains s.r.o. & Kotlin Contributors",
        license = "Apache-2.0",
    ),
    ThirdPartyNotice(
        name = "AndroidX & Jetpack Compose / CameraX / Room / DataStore",
        copyright = "The Android Open Source Project",
        license = "Apache-2.0",
    ),
    ThirdPartyNotice(
        name = "desugar_jdk_libs",
        copyright = "The Android Open Source Project",
        license = "GPL-2.0 + Classpath Exception",
    ),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutLicenseSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var showFullLicense by rememberSaveable { mutableStateOf(false) }
    var copiedRepo by remember { mutableStateOf(false) }

    val fullLicenseText = remember(showFullLicense) {
        if (!showFullLicense) {
            ""
        } else {
            runCatching {
                context.assets.open("LICENSE").bufferedReader().use { it.readText() }
            }.getOrDefault("Apache License, Version 2.0 (http://www.apache.org/licenses/LICENSE-2.0)")
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Panel,
        shape = InstrumentShape,
        dragHandle = null,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 620.dp)
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("关于与开源许可", color = Paper, style = MaterialTheme.typography.titleMedium)
                LeicaTextAction(text = "关闭", color = Muted, onClick = onDismiss)
            }

            HorizontalDivider(thickness = 0.5.dp, color = PanelSoft)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // App copyright & Apache-2.0 notice
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("光匣 · GuangXia", color = Paper, style = MaterialTheme.typography.headlineMedium)
                        Text(
                            text = "v${BuildConfig.VERSION_NAME}",
                            color = Muted,
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            modifier = Modifier.padding(bottom = 3.dp),
                        )
                    }
                    Text(
                        text = "Copyright © 2026 nina-CP200",
                        color = Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        text = "本项目依据 Apache License, Version 2.0 开源发布。分发或衍生版本须保留本版权声明、NOTICE 文件及协议全文；软件按“现状（AS IS）”提供，不附带任何明示或默示担保。",
                        color = Muted,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }

                // Offline-safe repository URL (tap to copy)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(BorderStroke(0.5.dp, PanelSoft), ControlShape)
                        .clickable {
                            clipboard.setText(AnnotatedString("https://github.com/nina-CP200/guangxia"))
                            copiedRepo = true
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "github.com/nina-CP200/guangxia",
                        color = Paper,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                    Text(
                        text = if (copiedRepo) "已复制" else "复制地址",
                        color = if (copiedRepo) LeicaRed else Muted,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }

                HorizontalDivider(thickness = 0.5.dp, color = PanelSoft)

                // Third-party notices
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "第三方开源组件（NOTICE）",
                        color = Muted,
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp),
                    )
                    thirdPartyNotices.forEach { item ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Top,
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 10.dp),
                            ) {
                                Text(item.name, color = Paper, style = MaterialTheme.typography.bodySmall)
                                Text(item.copyright, color = MutedDim, style = MaterialTheme.typography.labelSmall)
                            }
                            Text(
                                text = item.license,
                                color = Muted,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }

                HorizontalDivider(thickness = 0.5.dp, color = PanelSoft)

                // Expandable full Apache-2.0 text loaded straight from APK assets/LICENSE
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 36.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { showFullLicense = !showFullLicense },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Apache License 2.0 完整正文", color = Paper, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = if (showFullLicense) "收起" else "展开",
                        color = LeicaRed,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                AnimatedVisibility(showFullLicense) {
                    Text(
                        text = fullLicenseText,
                        color = Muted,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            lineHeight = 14.sp,
                            letterSpacing = 0.sp,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Carbon, ControlShape)
                            .border(BorderStroke(0.5.dp, PanelSoft), ControlShape)
                            .padding(12.dp),
                    )
                }

                Spacer(Modifier.height(4.dp))
            }
        }
    }
}
