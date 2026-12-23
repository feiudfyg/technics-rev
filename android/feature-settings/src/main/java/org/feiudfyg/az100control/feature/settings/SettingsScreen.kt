// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

package org.feiudfyg.az100control.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.feiudfyg.az100control.core.UiAction
import org.feiudfyg.az100control.core.UiState
import org.feiudfyg.az100control.core.designsystem.components.Az100Card
import org.feiudfyg.az100control.core.designsystem.components.SettingSwitch
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    state: UiState,
    buildHash: String,
    onAction: (UiAction) -> Unit,
    openBluetoothSettings: () -> Unit,
) {
    var safeVolume by remember(state.safeMaxVolume) {
        mutableFloatStateOf(state.safeMaxVolume.toFloat())
    }
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item {
            Az100Card {
                Text("Headset", style = MaterialTheme.typography.titleMedium)
                Text(
                    "${state.model} · ${state.versionLeft.ifBlank { "—" }}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedButton(onClick = openBluetoothSettings) {
                    Text("System Bluetooth settings", maxLines = 1)
                }
            }
        }
        item {
            Az100Card(spacing = 4.dp) {
                Text("Features", style = MaterialTheme.typography.titleMedium)
                SettingSwitch("Multipoint", state.multipoint) {
                    onAction(UiAction.SetMultipoint(it))
                }
                SettingSwitch("Wearing detection", state.wearingDetection) {
                    onAction(UiAction.SetWearingDetection(it))
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                AutoPowerOffPicker(state.autoPowerOff) {
                    onAction(UiAction.SetAutoPowerOff(it))
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Safe max volume", style = MaterialTheme.typography.bodyMedium)
                    Text("${safeVolume.roundToInt()}%", style = MaterialTheme.typography.bodyMedium)
                }
                Slider(
                    value = safeVolume,
                    onValueChange = { safeVolume = it },
                    onValueChangeFinished = {
                        onAction(UiAction.SetSafeMaxVolume(safeVolume.roundToInt()))
                    },
                    valueRange = 20f..100f,
                )
            }
        }
        item {
            Text(
                "Build $buildHash · Author feiudfyg",
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun AutoPowerOffPicker(current: Int, onChange: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val options = listOf(
        0 to "Never",
        5 to "5 minutes",
        10 to "10 minutes",
        30 to "30 minutes",
        60 to "1 hour",
    )
    val label = options.firstOrNull { it.first == current }?.second ?: "Never"
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Auto power off", style = MaterialTheme.typography.bodyMedium)
        Box {
            TextButton(onClick = { expanded = true }) {
                Text(label, maxLines = 1)
                Icon(Icons.Outlined.ArrowDropDown, contentDescription = null)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                options.forEach { (minutes, text) ->
                    DropdownMenuItem(
                        text = { Text(text) },
                        onClick = {
                            expanded = false
                            onChange(minutes)
                        },
                    )
                }
            }
        }
    }
}
