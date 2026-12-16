package io.github.bakaakari.lumixlink

import io.github.bakaakari.lumixlink.protocol.LumixBleProtocol.AdvertState
import org.junit.Assert.assertEquals
import org.junit.Test
import io.github.bakaakari.lumixlink.protocol.LumixBleProtocol.Advert

class PowerStateTest {
    @Test fun blocksAllPowerOffAdvertisementsIncludingAutoTransfer() {
        for (code in 0..255) {
            assertEquals("advert $code", code in setOf(4, 6, 9), AdvertState.of(code).reportsPowerOff)
        }
    }

    @Test fun onlyFreshNormalReportFromSelectedBodyCanStartGatt() {
        for (code in 0..255) {
            val ad = Advert(AdvertState.of(code), code, "AABBCCDDEE")
            assertEquals(code == 0, ad.allowsAutoLink("AABBCCDDEE", 10, 11, 15))
            assertEquals(false, ad.allowsAutoLink("1122334455", 10, 11, 15))
            assertEquals(false, ad.allowsAutoLink("AABBCCDDEE", 10, 9, 15))
            assertEquals(false, ad.allowsAutoLink("AABBCCDDEE", 10, 11, 2_000_000_000))
        }
    }
}
