// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

package org.feiudfyg.az100control.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import org.feiudfyg.az100control.core.BuiltInPresets
import org.feiudfyg.az100control.core.SoundMode
import org.feiudfyg.az100control.core.UiState
import org.feiudfyg.az100control.core.designsystem.theme.Az100Theme
import org.feiudfyg.az100control.feature.home.HomeScreen
import org.feiudfyg.az100control.feature.settings.SettingsScreen
import org.feiudfyg.az100control.feature.sound.SoundScreen
import org.feiudfyg.az100control.feature.updates.UpdatesScreen

private val PreviewState = UiState(
    connected = true,
    batteryLeft = 84,
    batteryRight = 81,
    caseBattery = 63,
    versionLeft = "JNZ1ZE 1.040",
    versionRight = "JNZ1ZE 1.040",
    soundMode = SoundMode.CUSTOM2,
    bands = BuiltInPresets.ancOn.bands,
    masterGain = -7.5,
)

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun HomePreview() {
    Az100Theme {
        Surface { HomeScreen(PreviewState, {}, {}) }
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun SoundPreview() {
    Az100Theme {
        Surface { SoundScreen(PreviewState, {}) }
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun UpdatesPreview() {
    Az100Theme {
        Surface { UpdatesScreen(PreviewState, {}) }
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun SettingsPreview() {
    Az100Theme {
        Surface { SettingsScreen(PreviewState, "preview", {}, {}) }
    }
}
