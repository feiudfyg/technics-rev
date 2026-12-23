// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

package org.feiudfyg.az100control.feature.sound

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.feiudfyg.az100control.core.BuiltInPresets
import org.feiudfyg.az100control.core.MAX_EQ_BANDS
import org.feiudfyg.az100control.core.NoiseMode
import org.feiudfyg.az100control.core.PeqBand
import org.feiudfyg.az100control.core.UiAction
import org.feiudfyg.az100control.core.UiState
import org.feiudfyg.az100control.core.bandTypeName
import org.feiudfyg.az100control.core.firmwareNeedsUpdate
import org.feiudfyg.az100control.core.nextBand
import org.feiudfyg.az100control.core.designsystem.components.Az100Card
import org.feiudfyg.az100control.core.designsystem.components.Firmware103Note
import org.feiudfyg.az100control.core.designsystem.components.SoundModePicker

@Composable
fun SoundScreen(state: UiState, onAction: (UiAction) -> Unit) {
    val slot = state.soundMode.slot
    val builtIn = BuiltInPresets.forMode(state.soundMode)
    val realtimeAvailable = !firmwareNeedsUpdate(state)
    Column(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f),
        ) {
            item {
                SoundModePicker(state.soundMode) { onAction(UiAction.SelectSoundMode(it)) }
            }
            if (slot == null) {
                if (builtIn != null) {
                    item {
                        Az100Card(contentPadding = PaddingValues(12.dp), spacing = 6.dp) {
                            Text("Response preview", style = MaterialTheme.typography.titleSmall)
                            EqCurvePreview(builtIn.bands, builtIn.ancOn)
                        }
                    }
                }
            } else {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Parametric EQ", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "Apply is temporary; Save writes C$slot.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        NumberField("Master gain (dB)", state.masterGain, -24.0, 6.0) {
                            onAction(UiAction.SetDraftMasterGain(it))
                        }
                    }
                }
                item {
                    Az100Card(contentPadding = PaddingValues(12.dp), spacing = 6.dp) {
                        Text("Response preview", style = MaterialTheme.typography.titleSmall)
                        EqCurvePreview(state.bands, state.noiseMode == NoiseMode.ANC)
                    }
                }
                itemsIndexed(state.bands) { index, band ->
                    BandCard(
                        index = index,
                        band = band,
                        canRemove = state.bands.size > 1,
                        onChange = { updated ->
                            onAction(
                                UiAction.SetDraftBands(
                                    state.bands.toMutableList().also { it[index] = updated }
                                )
                            )
                        },
                        onRemove = {
                            onAction(
                                UiAction.SetDraftBands(
                                    state.bands.toMutableList().also { it.removeAt(index) }
                                )
                            )
                        },
                    )
                }
                if (state.bands.size < MAX_EQ_BANDS) {
                    item {
                        OutlinedButton(
                            onClick = {
                                onAction(
                                    UiAction.SetDraftBands(state.bands + nextBand(state.bands.size))
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Add band · ${state.bands.size}/$MAX_EQ_BANDS", maxLines = 1)
                        }
                    }
                }
                if (!realtimeAvailable) {
                    item { Firmware103Note() }
                }
            }
        }
        if (slot != null) {
            Surface(tonalElevation = 3.dp) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (state.busy) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                onAction(UiAction.ApplyRealtime(state.bands, state.masterGain))
                            },
                            enabled = state.connected && !state.busy && realtimeAvailable,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        ) { Text("Apply", maxLines = 1) }
                        Button(
                            onClick = {
                                onAction(UiAction.SaveCustom(slot, state.bands, state.masterGain))
                            },
                            enabled = state.connected && !state.busy,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        ) { Text("Save C$slot", maxLines = 1) }
                        OutlinedButton(
                            onClick = { onAction(UiAction.ResetToOriginal) },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        ) { Text("Original", maxLines = 1) }
                    }
                }
            }
        }
    }
}

@Composable
private fun BandCard(
    index: Int,
    band: PeqBand,
    canRemove: Boolean,
    onChange: (PeqBand) -> Unit,
    onRemove: () -> Unit,
) {
    Az100Card(contentPadding = PaddingValues(12.dp), spacing = 8.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Band ${index + 1}", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.weight(1f))
            TypePicker(band.type) { onChange(band.copy(type = it)) }
            if (canRemove) {
                TextButton(
                    onClick = onRemove,
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) { Text("Remove", maxLines = 1) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField("Hz", band.freq, 20.0, 20000.0, Modifier.weight(1f)) {
                onChange(band.copy(freq = it))
            }
            NumberField("Gain", band.gain, -12.0, 12.0, Modifier.weight(1f)) {
                onChange(band.copy(gain = it))
            }
            NumberField("Q", band.q, 0.1, 10.0, Modifier.weight(1f)) {
                onChange(band.copy(q = it))
            }
        }
    }
}

@Composable
private fun TypePicker(type: Int, onChange: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) { Text(bandTypeName(type)) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            listOf(2 to "Peaking", 3 to "Low shelf", 4 to "High shelf").forEach { (value, label) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = {
                        expanded = false
                        onChange(value)
                    },
                )
            }
        }
    }
}

@Composable
private fun NumberField(
    label: String,
    value: Double,
    min: Double,
    max: Double,
    modifier: Modifier = Modifier,
    onChange: (Double) -> Unit,
) {
    var text by remember(value) { mutableStateOf(formatNumber(value)) }
    var focused by remember { mutableStateOf(false) }

    fun commit() {
        val parsed = text.toDoubleOrNull() ?: value
        val clamped = parsed.coerceIn(min, max)
        text = formatNumber(clamped)
        if (clamped != value) onChange(clamped)
    }

    OutlinedTextField(
        value = text,
        onValueChange = { next ->
            if (next.isEmpty() ||
                next == "-" ||
                next == "." ||
                next == "-." ||
                next.toDoubleOrNull() != null
            ) {
                text = next
                next.toDoubleOrNull()?.let {
                    when {
                        it > max -> {
                            text = formatNumber(max)
                            onChange(max)
                        }
                        it in min..max -> onChange(it)
                    }
                }
            }
        },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier.onFocusChanged { state ->
            if (focused && !state.isFocused) commit()
            focused = state.isFocused
        },
    )
}

private fun formatNumber(value: Double): String =
    if (value == value.toInt().toDouble()) value.toInt().toString()
    else String.format(java.util.Locale.US, "%.2f", value)
