package io.github.bakaakari.opticlink.api

/**
 * First-class camera ecosystems supported by Optic Link.
 * Each brand plugs into the shell via [CameraDriver] and drives adaptive UI tokens & tabs.
 */
enum class CameraBrand(
    val id: String,
    val shortCode: String,
    val displayName: String,
    val capabilities: Set<CameraCapability>,
) {
    FUJIFILM(
        id = "fujifilm",
        shortCode = "FUJI",
        displayName = "FUJIFILM",
        capabilities = setOf(
            CameraCapability.BLE_WAKE,
            CameraCapability.WIFI_PTP,
            CameraCapability.FILM_SIM,
            CameraCapability.DUAL_SLOT,
            CameraCapability.REMOTE_SHUTTER_BLE,
            CameraCapability.CAMERA_GPS_PUSH,
            CameraCapability.OFFLINE_GPS_TRACK,
            CameraCapability.USB_SD_IMPORT,
        ),
    ),
    LUMIX(
        id = "lumix",
        shortCode = "LUMIX",
        displayName = "LUMIX",
        capabilities = setOf(
            CameraCapability.BLE_WAKE,
            CameraCapability.WIFI_CGI_UPNP,
            CameraCapability.LIVE_VIEW_UDP,
            CameraCapability.TOUCH_AF,
            CameraCapability.POWER_ZOOM,
            CameraCapability.REMOTE_SHUTTER_BLE,
            CameraCapability.CAMERA_GPS_PUSH,
            CameraCapability.OFFLINE_GPS_TRACK,
            CameraCapability.USB_SD_IMPORT,
            CameraCapability.CAMERA_POWER_OFF,
        ),
    ),
    USB_CARD(
        id = "usb_card",
        shortCode = "USB-C",
        displayName = "USB-C SD",
        capabilities = setOf(
            CameraCapability.USB_SD_IMPORT,
            CameraCapability.OFFLINE_GPS_TRACK,
        ),
    ),
    ;

    fun supports(capability: CameraCapability): Boolean = capability in capabilities

    companion object {
        fun fromId(id: String?): CameraBrand =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: FUJIFILM
    }
}

enum class CameraCapability {
    BLE_WAKE,
    WIFI_PTP,
    WIFI_CGI_UPNP,
    LIVE_VIEW_UDP,
    TOUCH_AF,
    POWER_ZOOM,
    FILM_SIM,
    DUAL_SLOT,
    REMOTE_SHUTTER_BLE,
    CAMERA_GPS_PUSH,
    OFFLINE_GPS_TRACK,
    USB_SD_IMPORT,
    CAMERA_POWER_OFF,
}

enum class CameraLinkPhase {
    OFFLINE,
    SEARCHING,
    BLE_READY,
    WIFI_JOINING,
    WIFI_CONNECTED,
    ERROR,
    ;

    val isLinked: Boolean get() = this == BLE_READY || this == WIFI_CONNECTED
    val isBusy: Boolean get() = this == SEARCHING || this == WIFI_JOINING
}

/** Unified cross-brand paired camera descriptor for the multi-brand garage switcher. */
data class UnifiedCameraDevice(
    val id: String,
    val brand: CameraBrand,
    val displayName: String,
    val badge: String,
    val subtitle: String,
    val addressOrSsid: String,
    val connected: Boolean = false,
    val lastSeenMs: Long = 0L,
)

data class CameraStatusSnapshot(
    val brand: CameraBrand,
    val phase: CameraLinkPhase = CameraLinkPhase.OFFLINE,
    val cameraName: String = "",
    val detail: String? = null,
    val wifiActive: Boolean = false,
    val bleActive: Boolean = false,
)

/**
 * Service Provider Interface implemented by each camera brand driver module
 * (`:driver-fujifilm`, `:driver-lumix`, and future `:driver-sony` / `:driver-ricoh`).
 */
interface CameraDriver {
    val brand: CameraBrand
    val capabilities: Set<CameraCapability> get() = brand.capabilities
    fun snapshot(): CameraStatusSnapshot
    fun releaseWifiLink()
    fun disconnectAll()
}
