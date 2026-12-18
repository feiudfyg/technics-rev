// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

package org.feiudfyg.az100control

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = Az100Repository(application)
    private val fotaUpdater = FotaUpdater(repository)
    val state = repository.state
    val selectedTab = MutableStateFlow(0)

    fun connect() = repository.connect()

    fun disconnect() = repository.disconnect()

    fun refreshBattery() = launch { repository.refreshBattery() }

    fun selectTab(index: Int) {
        selectedTab.value = index
    }

    fun selectSoundMode(mode: SoundMode) = launch { repository.selectSoundMode(mode) }

    fun setNoiseMode(mode: NoiseMode) = launch { repository.setNoiseMode(mode) }

    fun setAmbientLevel(level: Int) = launch { repository.setAmbientLevel(level) }

    fun setAdaptiveAnc(enabled: Boolean) = launch { repository.setAdaptiveAnc(enabled) }

    fun setMultipoint(enabled: Boolean) = launch { repository.setMultipoint(enabled) }

    fun setAutoPowerOff(minutes: Int) = launch { repository.setAutoPowerOff(minutes) }

    fun setWearingDetection(enabled: Boolean) =
        launch { repository.setWearingDetection(enabled) }

    fun setSafeMaxVolume(value: Int) = launch { repository.setSafeMaxVolume(value) }

    fun setConnectionMode(mode: ConnectionMode) = launch { repository.setConnectionMode(mode) }

    fun applyRealtime(bands: List<PeqBand>, master: Double) =
        launch { repository.applyRealtime(bands, master) }

    fun saveCustom(slot: Int, bands: List<PeqBand>, master: Double) =
        launch { repository.saveCustom(slot, bands, master) }

    fun resetToOriginal() = launch { repository.resetToOriginal() }

    fun startUpdate(packageInfo: UpdatePackage) = launch {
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

    fun setDraftBands(bands: List<PeqBand>) = repository.setDraftBands(bands)

    fun setDraftMasterGain(gain: Double) = repository.setDraftMasterGain(gain)

    fun clearMessages() = repository.clearMessages()

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) { block() }
    }

    override fun onCleared() {
        repository.close()
        super.onCleared()
    }
}
