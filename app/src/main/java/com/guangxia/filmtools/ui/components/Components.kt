package com.guangxia.filmtools.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.guangxia.filmtools.ui.theme.ControlShape
import com.guangxia.filmtools.ui.theme.InstrumentShape
import com.guangxia.filmtools.ui.theme.LeicaRed
import com.guangxia.filmtools.ui.theme.Muted
import com.guangxia.filmtools.ui.theme.MutedDim
import com.guangxia.filmtools.ui.theme.Panel
import com.guangxia.filmtools.ui.theme.PanelRaised
import com.guangxia.filmtools.ui.theme.PanelSoft
import com.guangxia.filmtools.ui.theme.Paper

@Composable
fun ScreenHeader(title: String, subtitle: String = "", trailing: (@Composable () -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                color = Paper,
                style = MaterialTheme.typography.headlineLarge,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = Muted,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        trailing?.invoke()
    }
}

@Composable
fun InstrumentPanel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = ControlShape,
        color = Panel,
        border = BorderStroke(0.5.dp, PanelSoft),
        content = { Column(Modifier.padding(16.dp)) { content() } },
    )
}

/**
 * Minimal Leica underline text toggle — zero pill boxes, clear active red hairline.
 */
@Composable
fun <T> SegmentSwitch(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEach { (value, label) ->
            val active = value == selected
            Column(
                modifier = Modifier
                    .heightIn(min = 36.dp)
                    .selectable(
                        selected = active,
                        onClick = { onSelect(value) },
                        role = Role.Tab,
                    )
                    .padding(horizontal = 2.dp, vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = label,
                    color = if (active) Paper else Muted,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                        letterSpacing = 0.6.sp,
                    ),
                )
                Box(
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .width(18.dp)
                        .height(1.5.dp)
                        .background(if (active) LeicaRed else Color.Transparent),
                )
            }
        }
    }
}

@Composable
fun LeicaTextAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = Paper,
    enabled: Boolean = true,
) {
    Box(
        modifier = modifier
            .heightIn(min = 40.dp)
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = if (enabled) color else MutedDim,
            style = MaterialTheme.typography.labelLarge.copy(
                fontSize = 13.sp,
                letterSpacing = 0.6.sp,
            ),
        )
    }
}

@Composable
fun leicaFieldColors(): TextFieldColors = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = Paper,
    unfocusedBorderColor = PanelSoft,
    focusedContainerColor = PanelRaised,
    unfocusedContainerColor = PanelRaised,
    focusedTextColor = Paper,
    unfocusedTextColor = Paper,
    focusedLabelColor = Muted,
    unfocusedLabelColor = Muted,
    cursorColor = LeicaRed,
)

@Composable
fun GuangXiaDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable (() -> Unit)? = null,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        shape = InstrumentShape,
        containerColor = Panel,
        tonalElevation = 0.dp,
        titleContentColor = Paper,
        textContentColor = Paper,
        title = title,
        text = text,
        confirmButton = confirmButton,
        dismissButton = dismissButton,
    )
}
