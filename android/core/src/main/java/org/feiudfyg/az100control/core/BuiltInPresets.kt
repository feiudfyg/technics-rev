// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

package org.feiudfyg.az100control.core

data class BuiltInPreset(
    val bands: List<PeqBand>,
    val ancOn: Boolean,
)

object BuiltInPresets {
    const val MASTER_GAIN = -7.5

    val ancOn = BuiltInPreset(
        bands = listOf(
            PeqBand(3, 29.07, 1.47, 1.13),
            PeqBand(2, 36.58, 1.54, 1.37),
            PeqBand(2, 232.26, -4.46, 0.37),
            PeqBand(2, 369.84, 0.41, 5.00),
            PeqBand(2, 981.20, 5.47, 0.73),
            PeqBand(2, 1063.27, -0.46, 3.50),
            PeqBand(2, 1296.62, 6.88, 2.49),
            PeqBand(2, 1309.22, -9.10, 1.04),
            PeqBand(2, 3713.61, 3.78, 1.32),
            PeqBand(2, 4818.68, 1.31, 2.91),
            PeqBand(2, 5982.37, 3.39, 0.59),
            PeqBand(2, 6476.29, -4.60, 2.66),
            PeqBand(4, 8043.42, -1.94, 4.00),
            PeqBand(2, 8432.82, -5.76, 2.61),
            PeqBand(2, 10287.09, 1.08, 5.00),
        ),
        ancOn = true,
    )

    val ancOff = BuiltInPreset(
        bands = listOf(
            PeqBand(2, 30.93, -1.97, 0.97),
            PeqBand(3, 43.34, 2.40, 1.06),
            PeqBand(2, 133.85, 2.74, 1.33),
            PeqBand(2, 159.11, 3.25, 2.47),
            PeqBand(2, 166.12, -12.00, 0.99),
            PeqBand(2, 194.30, 3.58, 1.85),
            PeqBand(2, 880.41, 1.79, 1.01),
            PeqBand(2, 1181.95, -2.28, 0.84),
            PeqBand(2, 3242.40, 0.86, 1.91),
            PeqBand(2, 4912.46, 11.71, 0.81),
            PeqBand(4, 6951.13, 3.15, 2.66),
            PeqBand(2, 8380.09, -4.80, 5.00),
            PeqBand(2, 8809.98, -4.67, 5.00),
            PeqBand(2, 9327.14, -4.54, 4.75),
            PeqBand(2, 10112.03, -8.55, 1.25),
        ),
        ancOn = false,
    )

    fun forMode(mode: SoundMode): BuiltInPreset? = when (mode) {
        SoundMode.ANC_ON -> ancOn
        SoundMode.ANC_OFF -> ancOff
        else -> null
    }
}
