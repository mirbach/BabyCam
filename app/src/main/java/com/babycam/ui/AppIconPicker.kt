package com.babycam.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.babycam.AppIcon
import com.babycam.AppIcons
import com.babycam.R

/** Six launcher icons in two rows of three; the chosen one has an amber ring. */
@Composable
fun AppIconPicker() {
    val ctx = LocalContext.current
    var chosen by remember { mutableStateOf(AppIcons.current(ctx)) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AppIcon.entries.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                row.forEach { icon ->
                    IconChoice(icon, selected = icon == chosen, Modifier.weight(1f)) {
                        if (icon != chosen) {
                            AppIcons.set(ctx, icon)
                            chosen = icon
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun IconChoice(icon: AppIcon, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(
        modifier.clip(MaterialTheme.shapes.medium)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier.size(64.dp)
                .border(3.dp, if (selected) c.primary else Color.Transparent, CircleShape)
                .padding(5.dp)
                .clip(CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            // A launcher shows the middle two thirds of the 108dp adaptive icon, so draw it 1.5x and let the circle crop it.
            Image(painterResource(R.drawable.ic_launcher_bg), null, Modifier.requiredSize(81.dp))
            Image(painterResource(icon.foreground), null, Modifier.requiredSize(81.dp))
        }
        Text(
            stringResource(icon.label),
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) c.onSurface else c.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
