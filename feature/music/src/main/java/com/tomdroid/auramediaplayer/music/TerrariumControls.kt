package com.tomdroid.auramediaplayer.music

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun TerrariumControls(
    gardens: List<Garden>, spatialSound: Boolean, status: SpeakerStatus, onSpatialSound: (Boolean) -> Unit,
    onAdd: (GardenStyle) -> Unit, onEdit: (Garden) -> Unit, onRemove: (Garden) -> Unit,
    onPreset: (List<SpeakerRoute>) -> Unit, modifier: Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(selected = spatialSound, onClick = { onSpatialSound(!spatialSound) },
                label = { Text("Spatial sound") })
            ChoiceMenu("Add terrarium", GardenStyle.entries, GardenStyle::label, onAdd)
            TextButton(onClick = { onPreset(listOf(SpeakerRoute.LEFT, SpeakerRoute.RIGHT)) }) { Text("Stereo pair") }
            TextButton(onClick = { onPreset(listOf(SpeakerRoute.BASS, SpeakerRoute.MID, SpeakerRoute.TREBLE)) }) {
                Text("Bass, mids, treble")
            }
        }
        if (status == SpeakerStatus.UNAVAILABLE && spatialSound) {
            Text("The current audio output could not start spatial sound. Music will use the player output.",
                style = MaterialTheme.typography.bodySmall)
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
            items(gardens, key = { it.id }) { garden ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("#${garden.id}", style = MaterialTheme.typography.labelLarge)
                    ChoiceMenu(garden.style.label, GardenStyle.entries, GardenStyle::label) { onEdit(garden.copy(style = it)) }
                    ChoiceMenu(garden.route.label, SpeakerRoute.entries, SpeakerRoute::label) { onEdit(garden.copy(route = it)) }
                    TextButton(onClick = { onRemove(garden) }, enabled = gardens.size > 1) { Text("Remove") }
                }
            }
        }
    }
}

@Composable
private fun <T> ChoiceMenu(label: String, values: List<T>, name: (T) -> String, choose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) { Text("$label ▾") }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            values.forEach { value ->
                DropdownMenuItem(text = { Text(name(value)) }, onClick = {
                    open = false
                    choose(value)
                })
            }
        }
    }
}
