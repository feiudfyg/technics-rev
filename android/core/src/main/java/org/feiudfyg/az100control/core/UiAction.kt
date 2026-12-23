// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

package org.feiudfyg.az100control.core

sealed interface UiAction {
    data object Connect : UiAction
    data object Disconnect : UiAction
    data object RefreshBattery : UiAction

    data class SelectSoundMode(val mode: SoundMode) : UiAction
    data class SetNoiseMode(val mode: NoiseMode) : UiAction
    data class SetAmbientLevel(val level: Int) : UiAction
    data class SetAdaptiveAnc(val enabled: Boolean) : UiAction
    data class SetMultipoint(val enabled: Boolean) : UiAction
    data class SetAutoPowerOff(val minutes: Int) : UiAction
    data class SetWearingDetection(val enabled: Boolean) : UiAction
    data class SetSafeMaxVolume(val value: Int) : UiAction
    data class SetConnectionMode(val mode: ConnectionMode) : UiAction

    data class ApplyRealtime(val bands: List<PeqBand>, val master: Double) : UiAction
    data class SaveCustom(val slot: Int, val bands: List<PeqBand>, val master: Double) : UiAction
    data object ResetToOriginal : UiAction
    data class SetDraftBands(val bands: List<PeqBand>) : UiAction
    data class SetDraftMasterGain(val gain: Double) : UiAction
    data class StartUpdate(val packageInfo: UpdatePackage) : UiAction
}
