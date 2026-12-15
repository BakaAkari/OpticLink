package pl.mwgo.ffsync

import android.content.Context
import io.github.bakaakari.opticlink.api.CameraBrand
import io.github.bakaakari.opticlink.api.CameraDriver
import io.github.bakaakari.opticlink.api.CameraLinkPhase
import io.github.bakaakari.opticlink.api.CameraStatusSnapshot

/**
 * [CameraDriver] SPI adapter exposing Fujifilm BLE + Wi-Fi PTP stack to Optic Link's
 * [io.github.bakaakari.opticlink.api.ConnectionCoordinator].
 */
class FujifilmDriver(private val appContext: Context) : CameraDriver {
    override val brand: CameraBrand = CameraBrand.FUJIFILM

    override fun snapshot(): CameraStatusSnapshot {
        val prefs = Prefs(appContext)
        val status = CameraStatus.current(appContext, prefs)
        val phase = when (status) {
            CameraStatus.WIFI -> CameraLinkPhase.WIFI_CONNECTED
            CameraStatus.BLUETOOTH -> CameraLinkPhase.BLE_READY
            CameraStatus.CONNECTING -> CameraLinkPhase.WIFI_JOINING
            CameraStatus.SEARCHING -> CameraLinkPhase.SEARCHING
            CameraStatus.FAILED -> CameraLinkPhase.ERROR
            CameraStatus.OFF, CameraStatus.UNCHOSEN, CameraStatus.STANDBY -> CameraLinkPhase.OFFLINE
        }
        val detail = (CameraPhotos.state as? CameraPhotos.State.Failed)?.reason
            ?: (CameraPhotos.state as? CameraPhotos.State.Busy)?.detail
        return CameraStatusSnapshot(
            brand = CameraBrand.FUJIFILM,
            phase = phase,
            cameraName = prefs.cameraName,
            detail = detail,
            wifiActive = CameraPhotos.active,
            bleActive = CameraLinkService.instance?.ready == true,
        )
    }

    override fun releaseWifiLink() {
        if (CameraPhotos.downloading) CameraPhotos.stopImport()
        CameraPhotos.close()
    }

    override fun disconnectAll() {
        releaseWifiLink()
        CameraAutoConnect.stop()
        CameraLinkService.stop(appContext)
    }
}
