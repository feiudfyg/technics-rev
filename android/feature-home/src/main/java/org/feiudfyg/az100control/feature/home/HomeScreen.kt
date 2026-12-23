// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

package org.feiudfyg.az100control.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryFull
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.feiudfyg.az100control.core.ConnectionMode
import org.feiudfyg.az100control.core.NoiseMode
import org.feiudfyg.az100control.core.UiAction
import org.feiudfyg.az100control.core.UiState
import org.feiudfyg.az100control.core.designsystem.components.Az100Card
import org.feiudfyg.az100control.core.designsystem.components.SettingSwitch
import org.feiudfyg.az100control.core.designsystem.components.SoundModePicker
import org.feiudfyg.az100control.core.designsystem.components.StatusBadge
import kotlin.math.roundToInt

@Composable
fun HomeScreen(
    state: UiState,
    onAction: (UiAction) -> Unit,
    onOpenSound: () -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item { ConnectionCard(state, onAction) }
        item { BatteryCard(state) }
        item { NoiseCard(state, onAction) }
        item { SoundCard(state, onAction, onOpenSound) }
        item { LinkCard(state, onAction) }
    }
}

@Composable
private fun ConnectionCard(state: UiState, onAction: (UiAction) -> Unit) {
    Az100Card(spacing = 8.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Bluetooth, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(state.model, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.weight(1f))
            when {
                state.connected -> StatusBadge("Connected")
                state.connecting -> StatusBadge("Connecting")
                else -> AssistChip(
                    onClick = { onAction(UiAction.Connect) },
                    label = {
                        Text(
                            if (state.leAudio) "LC3 · Connect" else "Disconnected",
                            maxLines = 1,
                        )
                    },
                )
            }
        }
        if (!state.connected) {
            Text(
                if (state.leAudio) {
                    "LC3 is active. Tap Connect to reopen app controls, or choose a classic codec."
                } else {
                    "Pair the headset in system Bluetooth first."
                },
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (state.busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun BatteryCard(state: UiState) {
    Az100Card(spacing = 10.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.BatteryFull, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Battery", style = MaterialTheme.typography.titleMedium)
        }
        BatteryLine("Left", state.batteryLeft)
        BatteryLine("Right", state.batteryRight)
        if (state.caseBattery >= 0) BatteryLine("Case", state.caseBattery)
    }
}

@Composable
private fun BatteryLine(label: String, value: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.width(48.dp), style = MaterialTheme.typography.bodyMedium)
        LinearProgressIndicator(
            progress = { if (value < 0) 0f else value / 100f },
            modifier = Modifier.weight(1f).height(8.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(if (value < 0) "—" else "$value%", style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun NoiseCard(state: UiState, onAction: (UiAction) -> Unit) {
    var ambient by remember(state.ambientLevel) { mutableFloatStateOf(state.ambientLevel.toFloat()) }
    var ambientDragging by remember { mutableStateOf(false) }
    Az100Card(spacing = 10.dp) {
        Text("Noise control", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NoiseMode.entries.forEach { mode ->
                FilterChip(
                    selected = state.noiseMode == mode,
                    onClick = { onAction(UiAction.SetNoiseMode(mode)) },
                    label = {
                        Text(
                            when (mode) {
                                NoiseMode.ANC -> "ANC"
                                NoiseMode.AMBIENT -> "Ambient"
                                NoiseMode.OFF -> "Off"
                            }
                        )
                    },
                )
            }
        }
        if (state.noiseMode == NoiseMode.ANC) {
            SettingSwitch("Adaptive ANC", state.adaptiveAnc) {
                onAction(UiAction.SetAdaptiveAnc(it))
            }
        }
        if (state.noiseMode == NoiseMode.AMBIENT) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Ambient level", style = MaterialTheme.typography.bodyMedium)
                if (ambientDragging) {
                    Text("${ambient.roundToInt()}%", style = MaterialTheme.typography.bodyMedium)
                }
            }
            Slider(
                value = ambient,
                onValueChange = {
                    ambient = it
                    ambientDragging = true
                },
                onValueChangeFinished = {
                    ambientDragging = false
                    onAction(UiAction.SetAmbientLevel(ambient.roundToInt()))
                },
                valueRange = 0f..100f,
                enabled = state.connected,
            )
        }
    }
}

@Composable
private fun SoundCard(
    state: UiState,
    onAction: (UiAction) -> Unit,
    onOpenSound: () -> Unit,
) {
    Az100Card(spacing = 10.dp) {
        Text("Sound mode", style = MaterialTheme.typography.titleMedium)
        SoundModePicker(state.soundMode) { onAction(UiAction.SelectSoundMode(it)) }
        OutlinedButton(onClick = onOpenSound) {
            Text("Edit custom EQ", maxLines = 1)
        }
    }
}

@Composable
private fun LinkCard(state: UiState, onAction: (UiAction) -> Unit) {
    val current = when {
        state.leAudio -> ConnectionMode.LC3
        state.a2dpOption and 0x10 != 0 -> ConnectionMode.LDAC
        state.a2dpOption == 0 -> ConnectionMode.SBC
        else -> ConnectionMode.AAC
    }
    Az100Card(spacing = 10.dp) {
        Text("Connection", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ConnectionMode.entries.forEach { mode ->
                FilterChip(
                    selected = current == mode,
                    enabled = !state.busy,
                    onClick = { onAction(UiAction.SetConnectionMode(mode)) },
                    label = { Text(mode.label, maxLines = 1) },
                )
            }
        }
    }
}
