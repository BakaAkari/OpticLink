package pl.mwgo.ffsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FujifilmAwakeScanTest {

    private fun sample(
        manufacturer: Map<Int, ByteArray> = mapOf(0x04D8 to byteArrayOf(0x02, 0x01, 0x7F, 0x10, 0x55, 0x66, 0x77)),
        rssi: Int = -57,
    ) = FujifilmAdvertSample(
        connectable = true,
        legacy = true,
        primaryPhy = 1,
        secondaryPhy = 0,
        flags = 0x06,
        txPower = null,
        rssi = rssi,
        manufacturer = manufacturer,
        serviceUuids = listOf("91F1DE68-DFF6-466E-8B65-FF13B0F16FB8"),
        serviceDataUuids = emptyList(),
    )

    @Test
    fun `being seen is never taken for switched on`() {
        assertEquals(FujifilmPowerSignature.Verdict.UNVALIDATED, FujifilmPowerSignature.classify(sample()))
        assertEquals(FujifilmPowerSignature.Verdict.UNVALIDATED, FujifilmPowerSignature.classify(sample(manufacturer = emptyMap())))
    }

    @Test
    fun `the diagnostic keeps only payload headers and coarse signal`() {
        val line = sample().describe()
        assertTrue(line, line.contains("mfr=04d8/len7"))
        assertFalse(line, line.contains("02017f10"))
        assertTrue(line, line.contains("rssi~-50"))
        assertTrue(line, line.contains("svc=91f1de68"))
        assertFalse(line, line.contains("466e", ignoreCase = true))
        assertTrue(line, line.contains("conn=true") && line.contains("flags=0x06"))
    }

    @Test
    fun `the diagnostic survives redaction unchanged`() {
        val line = sample().describe()
        assertEquals(line, Diagnostics.redact(line, emptyList()))
    }

    @Test
    fun `samples with equal content count once`() {
        assertEquals(1, setOf(sample(), sample()).size)
        assertEquals(2, setOf(sample(), sample(rssi = -81)).size)
    }

    @Test fun requiresRepeatedFreshRemoteReportsAndVetoesStandby() {
        val remote = sample(emptyMap()).copy(serviceUuids = listOf(FujifilmPowerSignature.REMOTE))
        val standby = remote.copy(serviceUuids = listOf(FujifilmPowerSignature.STANDBY))
        val window = FujifilmPowerSignature.Window(100)
        assertFalse(window.accept(remote, 90, 120))
        assertFalse(window.accept(remote, 120, 120))
        assertTrue(window.accept(remote, 300000120, 300000120))
        assertFalse(window.accept(standby, 400000000, 400000000))
        assertFalse(window.accept(remote, 700000000, 700000000))
        assertFalse(window.accept(remote, 1200000000, 1200000000))
        assertEquals(FujifilmPowerSignature.Verdict.UNVALIDATED,
            FujifilmPowerSignature.classify(sample().copy(serviceUuids = remote.serviceUuids)))
    }
}
