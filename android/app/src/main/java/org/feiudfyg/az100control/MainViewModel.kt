// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

package org.feiudfyg.az100control

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.feiudfyg.az100control.core.Az100Repository
import org.feiudfyg.az100control.core.FotaState
import org.feiudfyg.az100control.core.FotaUpdater
import org.feiudfyg.az100control.core.PanasonicClient
import org.feiudfyg.az100control.core.UiAction
import org.feiudfyg.az100control.core.UpdatePackage

class MainViewModel(
    application: Application,
    private val savedStateHandle: SavedStateHandle,
) : AndroidViewModel(application) {
    private val repository = Az100Repository(application)
    private val fotaUpdater = FotaUpdater(repository)

    val state = repository.state
    val selectedTab: StateFlow<Int> = savedStateHandle.getStateFlow(KEY_SELECTED_TAB, 0)

    fun selectTab(index: Int) {
        savedStateHandle[KEY_SELECTED_TAB] = index.coerceIn(0, TAB_COUNT - 1)
    }

    fun connect() = repository.connect()

    fun disconnect() = repository.disconnect()

    fun refreshBattery() = launch { repository.refreshBattery() }

    fun onAction(action: UiAction) {
        when (action) {
            UiAction.Connect -> connect()
            UiAction.Disconnect -> disconnect()
            UiAction.RefreshBattery -> refreshBattery()
            is UiAction.SelectSoundMode -> launch { repository.selectSoundMode(action.mode) }
            is UiAction.SetNoiseMode -> launch { repository.setNoiseMode(action.mode) }
            is UiAction.SetAmbientLevel -> launch { repository.setAmbientLevel(action.level) }
            is UiAction.SetAdaptiveAnc -> launch { repository.setAdaptiveAnc(action.enabled) }
            is UiAction.SetMultipoint -> launch { repository.setMultipoint(action.enabled) }
            is UiAction.SetAutoPowerOff -> launch { repository.setAutoPowerOff(action.minutes) }
            is UiAction.SetWearingDetection ->
                launch { repository.setWearingDetection(action.enabled) }
            is UiAction.SetSafeMaxVolume -> launch { repository.setSafeMaxVolume(action.value) }
            is UiAction.SetConnectionMode -> launch { repository.setConnectionMode(action.mode) }
            is UiAction.ApplyRealtime ->
                launch { repository.applyRealtime(action.bands, action.master) }
            is UiAction.SaveCustom ->
                launch { repository.saveCustom(action.slot, action.bands, action.master) }
            UiAction.ResetToOriginal -> launch { repository.resetToOriginal() }
            is UiAction.SetDraftBands -> repository.setDraftBands(action.bands)
            is UiAction.SetDraftMasterGain -> repository.setDraftMasterGain(action.gain)
            is UiAction.StartUpdate -> startUpdate(action.packageInfo)
        }
    }

    fun clearMessages() = repository.clearMessages()

    private fun startUpdate(packageInfo: UpdatePackage) = launch {
        repository.state.value = repository.state.value.copy(
            busy = true,
            fota = FotaState(running = true, phase = "Downloading ${packageInfo.kind.displayName}"),
            message = null,
            error = null,
        )
        try {
            val file = PanasonicClient.download(
                getApplication<Application>(),
                packageInfo,
            ) { read, total ->
                val progress = if (total > 0) (read.toFloat() / total).coerceIn(0f, 1f) else 0f
                repository.state.value = repository.state.value.copy(
                    fota = FotaState(
                        running = true,
                        phase = "Downloading ${packageInfo.kind.displayName}",
                        progress = progress,
                    )
                )
            }
            PanasonicClient.verify(file, packageInfo)
            fotaUpdater.flash(file) { phase, progress ->
                repository.state.value = repository.state.value.copy(
                    fota = FotaState(running = true, phase = phase, progress = progress)
                )
            }
        } catch (t: Throwable) {
            repository.state.value = repository.state.value.copy(
                busy = false,
                fota = FotaState(error = t.message ?: "Update failed"),
                error = t.message,
            )
        }
    }

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) { block() }
    }

    override fun onCleared() {
        repository.close()
        super.onCleared()
    }

    private companion object {
        const val KEY_SELECTED_TAB = "selected_tab"
        const val TAB_COUNT = 4
    }
}
