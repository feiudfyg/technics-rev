package dev.local.az100control

internal object HarmanPresets {
    const val MASTER_GAIN = -7.5

    val ancOff = listOf(
        PeqBand(3, 342.87, -5.81, 0.67),
        PeqBand(2, 4429.43, 2.75, 1.96),
        PeqBand(2, 14270.56, -10.52, 3.16),
        PeqBand(2, 7176.23, 2.39, 6.08),
        PeqBand(2, 9481.77, -3.97, 4.82),
        PeqBand(2, 19941.45, -6.31, 5.37),
        PeqBand(2, 3358.06, 4.31, 0.89),
        PeqBand(2, 8535.12, -6.24, 3.85),
        PeqBand(2, 1743.86, -2.32, 1.46),
        PeqBand(4, 15269.82, -4.11, 1.30),
    )

    val ancOn = listOf(
        PeqBand(3, 1000.0, -0.18, 4.01),
        PeqBand(2, 3444.90, 8.56, 0.83),
        PeqBand(2, 7739.50, -5.84, 0.17),
        PeqBand(2, 9003.54, -7.99, 2.58),
        PeqBand(2, 5737.63, 8.65, 1.01),
        PeqBand(2, 20.0, 1.54, 1.08),
        PeqBand(2, 1286.04, 5.93, 3.65),
        PeqBand(2, 183.41, -2.53, 0.56),
        PeqBand(2, 11014.26, 4.11, 3.17),
        PeqBand(4, 13886.0, -2.28, 3.76),
    )
}
