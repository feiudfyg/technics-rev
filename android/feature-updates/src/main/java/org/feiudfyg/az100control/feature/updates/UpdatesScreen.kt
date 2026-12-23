// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

package org.feiudfyg.az100control.feature.updates

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.feiudfyg.az100control.core.PanasonicClient
import org.feiudfyg.az100control.core.UiAction
import org.feiudfyg.az100control.core.UiState
import org.feiudfyg.az100control.core.UpdateKind
import org.feiudfyg.az100control.core.UpdatePackage
import org.feiudfyg.az100control.core.designsystem.components.Az100Card

@Composable
fun UpdatesScreen(state: UiState, onAction: (UiAction) -> Unit) {
    var pending by remember { mutableStateOf<UpdatePackage?>(null) }
    val busy = state.fota.running
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item {
            Az100Card {
                Text("Official updates", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Panasonic packages, verified before flashing.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "Out of case, above 70%. Keep connected.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        items(
            listOf(
                PanasonicClient.firmware104,
                PanasonicClient.firmware103,
                PanasonicClient.voiceJa,
            )
        ) { packageInfo ->
            Az100Card {
                Text(packageInfo.kind.displayName, style = MaterialTheme.typography.titleMedium)
                Text(
                    when (packageInfo.kind) {
                        UpdateKind.FIRMWARE_104 ->
                            "Security update; real-time Apply needs 1.030."
                        UpdateKind.FIRMWARE_103 ->
                            "15-band EQ; saved slots also work on 1.040."
                        UpdateKind.VOICE_JA ->
                            "Adds Japanese prompts."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Button(
                    onClick = { pending = packageInfo },
                    enabled = state.connected && !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(updateActionLabel(packageInfo, state), maxLines = 1)
                }
            }
        }
        if (state.fota.running || state.fota.error != null || state.fota.completed) {
            item {
                Az100Card {
                    Text(state.fota.phase.ifBlank { "Update" })
                    if (state.fota.running) {
                        LinearProgressIndicator(
                            progress = { state.fota.progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text("${(state.fota.progress * 100).toInt()}%")
                    }
                    state.fota.error?.let {
                        Text(it, color = MaterialTheme.colorScheme.error)
                    }
                    if (state.fota.completed) {
                        Text("The headset is rebooting. Reconnect after it appears in Bluetooth.")
                    }
                }
            }
        }
    }

    pending?.let { packageInfo ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = {
                Text(
                    when (packageInfo.kind) {
                        UpdateKind.FIRMWARE_104 -> "Upgrade firmware to 1.040?"
                        UpdateKind.FIRMWARE_103 -> "Downgrade firmware to 1.030?"
                        UpdateKind.VOICE_JA -> "Flash Japanese voice guidance?"
                    }
                )
            },
            text = {
                Text(
                    "This writes and commits the official package. Interruption can make the headset unusable. Both earbuds must be above 70%."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pending = null
                        onAction(UiAction.StartUpdate(packageInfo))
                    }
                ) { Text("Flash") }
            },
            dismissButton = {
                TextButton(onClick = { pending = null }) { Text("Cancel") }
            },
        )
    }
}

private fun updateActionLabel(packageInfo: UpdatePackage, state: UiState): String {
    val both103 = state.versionLeft.contains("1.030") && state.versionRight.contains("1.030")
    val both104 = state.versionLeft.contains("1.040") && state.versionRight.contains("1.040")
    return when (packageInfo.kind) {
        UpdateKind.FIRMWARE_104 ->
            if (both104) "Reinstall 1.040" else "Upgrade to 1.040"
        UpdateKind.FIRMWARE_103 ->
            if (both103) "Reinstall 1.030" else "Downgrade to 1.030"
        UpdateKind.VOICE_JA -> "Flash voice"
    }
}
