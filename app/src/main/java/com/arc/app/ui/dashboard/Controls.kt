package com.arc.app.ui.dashboard

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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

val LimitMode.chipLabel: String
    get() = when (this) {
        LimitMode.OFF -> "OFF"
        LimitMode.MIN_15 -> "15M"
        LimitMode.MIN_30 -> "30M"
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

/** Four pill chips (Off / 15m / 30m / Hard Block). Selected = inverted (white fill, black ink). */
@Composable
fun LimitChips(selected: LimitMode, onSelect: (LimitMode) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        LimitMode.entries.forEach { mode ->
            val isSelected = mode == selected
            val shape = RoundedCornerShape(50)
            Box(
                modifier = Modifier
                    .weight(if (mode == LimitMode.HARD_BLOCK) 1.6f else 1f)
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
                    text = mode.chipLabel,
                    style = ArcType.label.copy(fontSize = 10.5.sp, letterSpacing = 1.2.sp),
                    color = if (isSelected) ArcColors.Base else ArcColors.Muted,
                    maxLines = 1,
                    softWrap = false,
                    textAlign = TextAlign.Center,
                )
            }
        }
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
