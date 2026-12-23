// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

package org.feiudfyg.az100control.core

enum class NoiseMode(val label: String) {
    ANC("Noise cancelling"),
    AMBIENT("Ambient"),
    OFF("Off"),
}

enum class ConnectionMode(val label: String) {
    AAC("AAC"),
    LDAC("LDAC"),
    SBC("SBC"),
    LC3("LC3"),
}

enum class SoundMode(val label: String, val group: Int, val slot: Int?) {
    ORIGINAL("Original", 0, null),
    ANC_ON("ANC on", 1, null),
    ANC_OFF("ANC off", 2, null),
    CUSTOM1("Custom 1", 3, 1),
    CUSTOM2("Custom 2", 10, 2),
    CUSTOM3("Custom 3", 11, 3);

    val chipLabel: String
        get() = when (this) {
            ORIGINAL -> "Original"
            ANC_ON -> "ANC on"
            ANC_OFF -> "ANC off"
            else -> "C$slot"
        }
}

data class PeqBand(
    val type: Int = 2,
    val freq: Double = 1000.0,
    val gain: Double = 0.0,
    val q: Double = 1.4,
)

data class FotaState(
    val running: Boolean = false,
    val phase: String = "",
    val progress: Float = 0f,
    val error: String? = null,
    val completed: Boolean = false,
)

fun firmwareNeedsUpdate(state: UiState): Boolean =
    state.connected &&
        state.versionLeft.isNotBlank() &&
        state.versionRight.isNotBlank() &&
        (!isFirmware103(state.versionLeft) || !isFirmware103(state.versionRight))

fun isFirmware103(version: String): Boolean = Regex("""\b1\.030\b""").containsMatchIn(version)

data class UiState(
    val connecting: Boolean = false,
    val connected: Boolean = false,
    val error: String? = null,
    val model: String = "EAH-AZ100",
    val versionLeft: String = "",
    val versionRight: String = "",
    val batteryLeft: Int = -1,
    val batteryRight: Int = -1,
    val caseBattery: Int = -1,
    val noiseMode: NoiseMode = NoiseMode.ANC,
    val ambientLevel: Int = 50,
    val noiseLevel: Int = 100,
    val adaptiveAnc: Boolean = true,
    val soundMode: SoundMode = SoundMode.ORIGINAL,
    val bands: List<PeqBand> = defaultBands(),
    val masterGain: Double = -7.5,
    val multipoint: Boolean = false,
    val autoPowerOff: Int = 30,
    val wearingDetection: Boolean = true,
    val safeMaxVolume: Int = 70,
    val leAudio: Boolean = false,
    val a2dpOption: Int = 0x11,
    val busy: Boolean = false,
    val message: String? = null,
    val fota: FotaState = FotaState(),
)

const val MAX_EQ_BANDS = 15

fun defaultBands(): List<PeqBand> = listOf(
    PeqBand(3, 40.0, 0.0, 0.7),
    PeqBand(2, 80.0, 0.0, 1.4),
    PeqBand(2, 160.0, 0.0, 1.4),
    PeqBand(2, 280.0, 0.0, 1.4),
    PeqBand(2, 450.0, 0.0, 1.4),
    PeqBand(2, 700.0, 0.0, 1.4),
    PeqBand(2, 1000.0, 0.0, 1.4),
    PeqBand(2, 1500.0, 0.0, 1.4),
    PeqBand(2, 2200.0, 0.0, 1.4),
    PeqBand(2, 3200.0, 0.0, 1.4),
    PeqBand(2, 4500.0, 0.0, 1.4),
    PeqBand(2, 6500.0, 0.0, 1.4),
    PeqBand(2, 9000.0, 0.0, 1.4),
    PeqBand(2, 12000.0, 0.0, 1.4),
    PeqBand(4, 16000.0, 0.0, 0.7),
)

fun nextBand(bandCount: Int): PeqBand {
    val ratio = (bandCount.toDouble() / (MAX_EQ_BANDS - 1)).coerceIn(0.0, 1.0)
    return PeqBand(2, 20.0 * Math.pow(1000.0, ratio), 0.0, 1.4)
}

fun bandTypeName(type: Int): String = when (type) {
    2 -> "Peaking"
    3 -> "Low shelf"
    4 -> "High shelf"
    else -> "Peaking"
}
