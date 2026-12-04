package com.arc.app.ui.dashboard

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.arc.app.core.model.LimitMode
import com.arc.app.ui.theme.ArcColors
import com.arc.app.ui.theme.ArcType
import kotlin.math.roundToInt

fun LimitMode.chipLabel(customMinutes: Int, selected: Boolean): String = when (this) {
    LimitMode.OFF -> "OFF"
    LimitMode.MIN_15 -> "15M"
    LimitMode.MIN_30 -> "30M"
    LimitMode.CUSTOM -> if (selected) "${customMinutes}M" else "CUSTOM"
    LimitMode.HARD_BLOCK -> "HARD BLOCK"
}

/** Monochrome switch: white track when on, hairline outline when off. */
@Composable
fun ArcSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        colors = SwitchDefaults.colors(
            checkedThumbColor = ArcColors.Base,
            checkedTrackColor = ArcColors.Ink,
            checkedBorderColor = ArcColors.Ink,
            uncheckedThumbColor = ArcColors.Muted,
            uncheckedTrackColor = ArcColors.Base,
            uncheckedBorderColor = ArcColors.Border,
        ),
    )
}

/**
 * Pill chips: Off / 15m / 30m / Custom / Hard. Selected = inverted (white fill, black ink).
 * The Custom chip shows the user's own value once selected.
 */
@Composable
fun LimitChips(selected: LimitMode, customMinutes: Int, onSelect: (LimitMode) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        LimitMode.entries.forEach { mode ->
            val isSelected = mode == selected
            val shape = RoundedCornerShape(50)
            Box(
                modifier = Modifier
                    .weight(
                        when (mode) {
                            LimitMode.CUSTOM -> 1.35f
                            LimitMode.HARD_BLOCK -> 1.7f
                            else -> 1f
                        },
                    )
                    .height(34.dp)
                    .clip(shape)
                    .background(if (isSelected) ArcColors.Ink else ArcColors.Base)
                    .border(1.dp, if (isSelected) ArcColors.Ink else ArcColors.Border, shape)
                    .clickable { onSelect(mode) }
                    .semantics {
                        role = Role.RadioButton
                        this.selected = isSelected
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = mode.chipLabel(customMinutes, isSelected),
                    style = ArcType.label.copy(fontSize = 10.5.sp, letterSpacing = 0.8.sp),
                    color = if (isSelected) ArcColors.Base else ArcColors.Muted,
                    maxLines = 1,
                    softWrap = false,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** Generic pill chips, equal widths. Selected = inverted. */
@Composable
fun <T> ChoiceChips(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (value, label) ->
            val isSelected = value == selected
            val shape = RoundedCornerShape(50)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp)
                    .clip(shape)
                    .background(if (isSelected) ArcColors.Ink else ArcColors.Base)
                    .border(1.dp, if (isSelected) ArcColors.Ink else ArcColors.Border, shape)
                    .clickable { onSelect(value) }
                    .semantics {
                        role = Role.RadioButton
                        this.selected = isSelected
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = ArcType.label.copy(fontSize = 10.5.sp, letterSpacing = 0.8.sp),
                    color = if (isSelected) ArcColors.Base else ArcColors.Muted,
                    maxLines = 1,
                    softWrap = false,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/**
 * Monochrome slider that only reports the final value ([onCommit]) so dragging doesn't write
 * to storage on every frame. [label] renders the live value while dragging.
 */
@Composable
fun ArcSlider(
    value: Int,
    range: IntRange,
    step: Int,
    onCommit: (Int) -> Unit,
    label: (Int) -> String,
    modifier: Modifier = Modifier,
) {
    var dragging by remember(value) { mutableFloatStateOf(value.toFloat()) }
    val steps = ((range.last - range.first) / step - 1).coerceAtLeast(0)
    Column(modifier.fillMaxWidth()) {
        Text(label(dragging.roundToInt()), style = ArcType.value, color = ArcColors.Ink)
        Slider(
            value = dragging,
            onValueChange = { dragging = it },
            onValueChangeFinished = { onCommit(dragging.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = steps,
            colors = SliderDefaults.colors(
                thumbColor = ArcColors.Ink,
                activeTrackColor = ArcColors.Ink,
                inactiveTrackColor = ArcColors.Border,
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent,
            ),
        )
    }
}

/** A switch row with a monospace title and a muted description. */
@Composable
fun ToggleLine(title: String, body: String?, checked: Boolean, onToggle: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = ArcType.label, color = ArcColors.Ink)
            if (body != null) {
                Text(body, style = ArcType.body, color = ArcColors.Muted, modifier = Modifier.padding(top = 4.dp))
            }
        }
        ArcSwitch(checked = checked, onCheckedChange = onToggle, modifier = Modifier.padding(start = 12.dp))
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = ArcType.label,
        color = ArcColors.Muted,
        modifier = modifier.padding(top = 28.dp, bottom = 12.dp),
    )
}

/** Small bordered text button. */
@Composable
fun OutlineAction(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier
            .clip(shape)
            .border(1.dp, ArcColors.Border, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(label, style = ArcType.label, color = ArcColors.Ink)
    }
}
