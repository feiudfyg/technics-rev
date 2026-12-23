// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

package org.feiudfyg.az100control.core

import org.junit.Assert.assertEquals
import org.junit.Test

class PeqEngineTest {
    private val TWO_BAND =
        "0004000000010017000200906b00223b9f003ef457008b5c87004ebf7300a9ff7f00ff058c0008b571001fa18e007a446c00" +
        "0ddf0400dc020017000200906b00225b9e00c2675900bbb3860011b17400c7ff7f00ffbe8a00c0c872004a308d00c7b86d00" +
        "10dd040097050017000200906b0022d899005d446100227683005eb5790067ff7f00fff88400bc937800526d86001aa27500" +
        "f6d104009b060017000200906b0022689900031062008c2a830004357a001cff7f00ff7c84007b287900bad5850041717600" +
        "3bd004006a"

    private val EXTREME_SHELF =
        "000400000001000d0001007d0e008486f100f6760e000f1280002fde7f00f78609008702000d0001007d0e008186f1008e76" +
        "0e00a710800095e17f00a68609006605000d0001007d0e007484f1009a790e00b9088000adef7f007a850900c706000d0001" +
        "007d0e007384f1006c7a0e0006078000f1f07f00d2850900b9"

    @Test
    fun matchesVendorTwoBandVector() {
        val bands = listOf(
            PeqBand(2, 1000.0, 6.0, 1.0),
            PeqBand(2, 2000.0, -3.0, 2.0),
        )
        assertEquals(TWO_BAND, PeqEngine.generatePayload(bands, 0.0).toHex())
    }

    @Test
    fun matchesVendorExtremeShelfVector() {
        val bands = listOf(PeqBand(3, 100.0, 12.0, 10.0))
        assertEquals(EXTREME_SHELF, PeqEngine.generatePayload(bands, 0.0).toHex())
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
