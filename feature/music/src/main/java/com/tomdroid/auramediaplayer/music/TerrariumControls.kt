package com.tomdroid.auramediaplayer.music

import com.tomdroid.auramediaplayer.spatialaudio.SpeakerRoute
import com.tomdroid.auramediaplayer.spatialaudio.SpeakerStatus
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
    onPreset: (List<SpeakerRoute>) -> Unit, layouts: List<ListeningLayout>, onSave: (String) -> Unit,
    onLoad: (ListeningLayout) -> Unit, onDelete: (ListeningLayout) -> Unit,
    onTest: (Int) -> Unit, modifier: Modifier,
) {
    var naming by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    Column(modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(selected = spatialSound, onClick = { onSpatialSound(!spatialSound) },
                label = { Text("Spatial sound") })
            ChoiceMenu("Add terrarium", GardenStyle.entries.filter { !it.isSpeaker }, GardenStyle::label, onAdd)
            ChoiceMenu("Add speaker", GardenStyle.entries.filter { it.isSpeaker }, GardenStyle::label, onAdd)
            TextButton(onClick = { onPreset(listOf(SpeakerRoute.LEFT, SpeakerRoute.RIGHT)) }) { Text("Stereo pair") }
            TextButton(onClick = { onPreset(listOf(SpeakerRoute.BASS, SpeakerRoute.MID, SpeakerRoute.TREBLE)) }) {
                Text("Bass, mids, treble")
            }
        }
        Row {
            TextButton(onClick = { name = ""; naming = true }) { Text("Save layout") }
            if (layouts.isNotEmpty()) {
                ChoiceMenu("Load layout", layouts, ListeningLayout::name, onLoad)
                ChoiceMenu("Delete layout", layouts, ListeningLayout::name, onDelete)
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
                    ChoiceMenu(garden.route.label, SpeakerRoute.entries.filter { it.ordinal >= SpeakerRoute.MIX.ordinal }, SpeakerRoute::label) { onEdit(garden.copy(route = it)) }
                    if (garden.style == GardenStyle.SPEAKER) {
                        ChoiceMenu(garden.dispersion.label, SpeakerDispersion.entries, SpeakerDispersion::label) {
                            onEdit(garden.copy(dispersion = it))
                        }
                    }
                    if (garden.style.isSpeaker) TextButton(onClick = { onTest(garden.id) }) { Text("Test") }
                    TextButton(onClick = { onRemove(garden) }, enabled = gardens.size > 1) { Text("Remove") }
                }
            }
        }
    }
    if (naming) {
        val valid = name.isNotBlank() && layouts.none { it.name.equals(name.trim(), ignoreCase = true) }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { naming = false },
            title = { Text("Save room layout") },
            text = { androidx.compose.material3.OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") }) },
            confirmButton = { TextButton(enabled = valid, onClick = { onSave(name); naming = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { naming = false }) { Text("Cancel") } },
        )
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
