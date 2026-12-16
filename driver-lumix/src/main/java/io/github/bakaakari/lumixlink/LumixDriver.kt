package io.github.bakaakari.lumixlink

import android.content.Context
import io.github.bakaakari.lumixlink.service.BleLink
import io.github.bakaakari.lumixlink.service.LumixBackgroundService
import io.github.bakaakari.opticlink.api.CameraBrand
import io.github.bakaakari.opticlink.api.CameraDriver
import io.github.bakaakari.opticlink.api.CameraLinkPhase
import io.github.bakaakari.opticlink.api.CameraStatusSnapshot

/**
 * [CameraDriver] SPI adapter exposing Panasonic Lumix BLE + Wi-Fi CGI + UPnP + UDP LiveView
 * stack to Optic Link's [io.github.bakaakari.opticlink.api.ConnectionCoordinator].
 */
class LumixDriver(private val appContext: Context) : CameraDriver {
    override val brand: CameraBrand = CameraBrand.LUMIX

    override fun snapshot(): CameraStatusSnapshot {
        val wifi = LumixHub.wifi.value
        val ble = LumixHub.ble.status.value
        val phase = when {
            wifi.link == WifiLink.CONNECTED -> CameraLinkPhase.WIFI_CONNECTED
            wifi.link == WifiLink.JOINING || wifi.link == WifiLink.PAIRING -> CameraLinkPhase.WIFI_JOINING
            ble.link == BleLink.READY -> CameraLinkPhase.BLE_READY
            ble.link == BleLink.SCANNING || ble.link == BleLink.CONNECTING || ble.link == BleLink.HANDSHAKE ->
                CameraLinkPhase.SEARCHING
            ble.link == BleLink.ERROR || wifi.link == WifiLink.ERROR -> CameraLinkPhase.ERROR
            else -> CameraLinkPhase.OFFLINE
        }
        val activeCam = LumixHub.activeCamera
        val name = ble.deviceName
            ?: activeCam?.name
            ?: wifi.ssid
            ?: LumixHub.prefs.lastSsid
            ?: ""
        return CameraStatusSnapshot(
            brand = CameraBrand.LUMIX,
            phase = phase,
            cameraName = name,
            detail = wifi.detail ?: ble.detail,
            wifiActive = wifi.link in setOf(WifiLink.JOINING, WifiLink.PAIRING, WifiLink.CONNECTED),
            bleActive = ble.link == BleLink.READY,
        )
    }

    override fun releaseWifiLink() {
        LumixHub.releaseWifiOnly()
    }

    override fun disconnectAll() {
        LumixHub.disconnectAll()
        if (!LumixHub.prefs.offlineGpsTrack) LumixBackgroundService.stop(appContext)
    }
}
