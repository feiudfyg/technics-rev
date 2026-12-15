package dev.local.az100control

internal object HarmanPresets {
    const val MASTER_GAIN = -7.5

    val ancOn = listOf(
        PeqBand(3, 44.07, 1.89, 0.89),
        PeqBand(2, 6477.99, -8.6, 1.87),
        PeqBand(2, 1292.18, 4.05, 3.36),
        PeqBand(2, 554.43, -11.33, 0.27),
        PeqBand(2, 8680.14, -5.07, 3.57),
        PeqBand(2, 806.73, 5.92, 0.92),
        PeqBand(2, 5869.18, 5.17, 0.86),
        PeqBand(2, 3895.61, 6.32, 0.73),
        PeqBand(2, 440.76, 6.13, 0.58),
        PeqBand(4, 7910.46, -1.73, 4.0),
    )

    val ancOff = listOf(
        PeqBand(3, 39.18, 3.17, 0.3),
        PeqBand(2, 95.84, -4.04, 0.47),
        PeqBand(2, 91.25, 0.69, 1.33),
        PeqBand(2, 4980.2, 12.0, 0.53),
        PeqBand(2, 6244.39, -6.05, 2.13),
        PeqBand(2, 433.94, 2.0, 1.03),
        PeqBand(2, 782.92, 3.74, 0.89),
        PeqBand(2, 8974.32, -8.95, 2.49),
        PeqBand(2, 740.62, -5.33, 0.25),
        PeqBand(4, 8116.06, -1.84, 4.0),
    )
}
