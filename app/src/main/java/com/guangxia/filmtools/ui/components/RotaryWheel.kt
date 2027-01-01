package com.guangxia.filmtools.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.guangxia.filmtools.ui.theme.Carbon
import com.guangxia.filmtools.ui.theme.LeicaRed
import com.guangxia.filmtools.ui.theme.Muted
import com.guangxia.filmtools.ui.theme.MutedDim
import com.guangxia.filmtools.ui.theme.Paper
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

enum class KnurlSide { LEFT, RIGHT }

/**
 * Leica-inspired vertical mechanical drum wheel with continuous distance-based scale/alpha,
 * synchronized knurled edge grooves that move pixel-for-pixel with rotation, and smooth
 * programmatic spin when paired exposure values update.
 */
@Composable
fun MechanicalDrumWheel(
    label: String,
    roleTag: String,
    values: List<String>,
    selectedIndex: Int,
    onIndexChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    isManual: Boolean = true,
    onHeaderClick: (() -> Unit)? = null,
    locked: Boolean = false,
    placeholder: Boolean = false,
    knurlSide: KnurlSide = KnurlSide.LEFT,
    rowHeight: Dp = 42.dp,
    surfaceColor: Color = Carbon,
) {
    require(values.isNotEmpty()) { "滚轮至少需要一个档位" }
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val safeIndex = selectedIndex.coerceIn(0, values.lastIndex)
    val latestIndex by rememberUpdatedState(safeIndex)
    val latestOnIndexChange by rememberUpdatedState(onIndexChange)
    val latestLocked by rememberUpdatedState(locked)

    val wheelHeight = rowHeight * 3
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = safeIndex)
    val flingBehavior = rememberSnapFlingBehavior(lazyListState = listState)
    var lastHapticIndex by remember(values.size) { mutableIntStateOf(safeIndex) }
    var programmaticScroll by remember { mutableStateOf(false) }

    LaunchedEffect(listState, values.size) {
        snapshotFlow { listState.layoutInfo }
            .mapNotNull { layout ->
                val viewportCenter = (layout.viewportStartOffset + layout.viewportEndOffset) / 2
                layout.visibleItemsInfo.minByOrNull { item ->
                    abs(item.offset + item.size / 2 - viewportCenter)
                }?.index
            }
            .distinctUntilChanged()
            .collect { centeredIndex ->
                if (!programmaticScroll && !latestLocked) {
                    if (centeredIndex != latestIndex) latestOnIndexChange(centeredIndex)
                    if (listState.isScrollInProgress && centeredIndex != lastHapticIndex) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                }
                lastHapticIndex = centeredIndex
            }
    }

    // Smooth mechanical spin when driven programmatically by metering or paired wheel.
    LaunchedEffect(safeIndex, values.size, placeholder) {
        if (!placeholder && !listState.isScrollInProgress) {
            val layout = listState.layoutInfo
            val viewportCenter = (layout.viewportStartOffset + layout.viewportEndOffset) / 2
            val centeredIndex = layout.visibleItemsInfo.minByOrNull { item ->
                abs(item.offset + item.size / 2 - viewportCenter)
            }?.index
            if (centeredIndex == null) {
                programmaticScroll = true
                try {
                    listState.scrollToItem(safeIndex)
                } finally {
                    programmaticScroll = false
                    lastHapticIndex = safeIndex
                }
            } else if (centeredIndex != safeIndex) {
                programmaticScroll = true
                try {
                    listState.animateScrollToItem(safeIndex)
                } finally {
                    programmaticScroll = false
                    lastHapticIndex = safeIndex
                }
            }
        }
    }

    val density = LocalDensity.current
    val rowHeightPx = with(density) { rowHeight.toPx() }
    val scrollOffsetPx by remember(listState, rowHeightPx) {
        derivedStateOf {
            listState.firstVisibleItemIndex * rowHeightPx + listState.firstVisibleItemScrollOffset
        }
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(26.dp)
                .then(
                    if (onHeaderClick != null) {
                        Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onHeaderClick,
                        )
                    } else {
                        Modifier
                    },
                ),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                color = if (isManual && !locked) Paper else Muted,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, letterSpacing = 1.4.sp),
            )
            if (roleTag.isNotBlank()) {
                Text(
                    text = roleTag,
                    color = if (isManual && !locked) LeicaRed else MutedDim,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, letterSpacing = 1.sp),
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(wheelHeight)
                .semantics {
                    stateDescription = if (placeholder) "--" else values[safeIndex]
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        current = safeIndex.toFloat(),
                        range = 0f..values.lastIndex.toFloat(),
                        steps = (values.size - 2).coerceAtLeast(0),
                    )
                    if (!locked && !placeholder) {
                        setProgress { target ->
                            latestOnIndexChange(target.roundToInt().coerceIn(0, values.lastIndex))
                            true
                        }
                        customActions = listOf(
                            CustomAccessibilityAction("上一档") {
                                if (safeIndex > 0) latestOnIndexChange(safeIndex - 1)
                                safeIndex > 0
                            },
                            CustomAccessibilityAction("下一档") {
                                if (safeIndex < values.lastIndex) latestOnIndexChange(safeIndex + 1)
                                safeIndex < values.lastIndex
                            },
                        )
                    }
                },
        ) {
            // Animated knurled edge ticks rotating pixel-for-pixel with the drum
            Canvas(
                modifier = Modifier
                    .align(if (knurlSide == KnurlSide.LEFT) Alignment.CenterStart else Alignment.CenterEnd)
                    .padding(horizontal = 10.dp)
                    .width(6.dp)
                    .fillMaxHeight(),
            ) {
                val spacing = 8.dp.toPx()
                val shift = -(scrollOffsetPx % spacing)
                var y = shift
                while (y < size.height + spacing) {
                    if (y >= 0f && y <= size.height) {
                        val distFromCenter = abs(y - size.height / 2f) / (size.height / 2f)
                        val tickAlpha = (1f - distFromCenter * distFromCenter).coerceIn(0f, 1f) * 0.38f
                        drawLine(
                            color = Paper.copy(alpha = tickAlpha),
                            start = Offset(0f, y),
                            end = Offset(size.width, y),
                            strokeWidth = 1.dp.toPx(),
                        )
                    }
                    y += spacing
                }
            }

            if (placeholder) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "--",
                        color = MutedDim,
                        style = MaterialTheme.typography.displayMedium.copy(fontSize = 34.sp),
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    flingBehavior = flingBehavior,
                    userScrollEnabled = !locked,
                    contentPadding = PaddingValues(vertical = rowHeight),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    itemsIndexed(values, key = { index, _ -> index }) { index, value ->
                        val proximity by remember(index, listState) {
                            derivedStateOf {
                                val layout = listState.layoutInfo
                                val item = layout.visibleItemsInfo.firstOrNull { it.index == index }
                                    ?: return@derivedStateOf 0f
                                val viewportCenter = (layout.viewportStartOffset + layout.viewportEndOffset) / 2f
                                val itemCenter = item.offset + item.size / 2f
                                (1f - abs(itemCenter - viewportCenter) / item.size.coerceAtLeast(1)).coerceIn(0f, 1f)
                            }
                        }
                        val scale = 0.62f + 0.38f * proximity
                        val itemAlpha = if (locked) {
                            0.22f + 0.32f * proximity
                        } else {
                            0.22f + 0.78f * proximity
                        }
                        val itemColor = lerp(Muted, Paper, proximity)

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(rowHeight)
                                .clickable(
                                    enabled = !locked,
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) {
                                    if (index != latestIndex) {
                                        latestOnIndexChange(index)
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                    scope.launch {
                                        programmaticScroll = true
                                        try {
                                            listState.animateScrollToItem(index)
                                        } finally {
                                            programmaticScroll = false
                                            lastHapticIndex = index
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = value,
                                color = itemColor,
                                style = MaterialTheme.typography.displayMedium.copy(
                                    fontSize = if (value.length >= 6) 28.sp else 33.sp,
                                    fontWeight = FontWeight.Light,
                                ),
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .graphicsLayer {
                                        scaleX = scale
                                        scaleY = scale
                                        alpha = itemAlpha
                                    },
                            )
                        }
                    }
                }
            }

            // Cylindrical top & bottom edge fades
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(30.dp)
                    .background(Brush.verticalGradient(listOf(surfaceColor, Color.Transparent))),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(30.dp)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, surfaceColor))),
            )

            // Surgical Leica index tick
            Box(
                modifier = Modifier
                    .align(if (knurlSide == KnurlSide.LEFT) Alignment.CenterStart else Alignment.CenterEnd)
                    .size(width = 8.dp, height = 1.5.dp)
                    .background(if (isManual && !locked) LeicaRed else MutedDim),
            )
        }
    }
}
