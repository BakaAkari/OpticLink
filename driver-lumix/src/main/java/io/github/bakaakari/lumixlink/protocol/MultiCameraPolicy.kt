package io.github.bakaakari.lumixlink.protocol

/**
 * Pure (JVM-testable) multi-camera profile model & switching policy.
 *
 * Panasonic LUMIX cameras rotate their BLE Resolvable Private Address (RPA) MAC on every boot,
 * so camera identity MUST NEVER use Bluetooth MAC. Instead we anchor on the stable 5-byte
 * manufacturer serial (`0x003A` payload) or the camera's SoftAP SSID.
 */
data class CameraProfile(
    val id: String,
    val name: String,
    val serial: String? = null,
    val ssid: String? = null,
    val host: String = DEFAULT_HOST,
    val paired: Boolean = false,
    val lastSeenMs: Long = 0L,
    val bssid: String? = null,
    val frequencyMhz: Int? = null,
) {
    val spec: LumixCameraSpec? get() = LumixCameraModel.identifyAny(name, ssid)
    val displayName: String get() = LumixCameraModel.displayTitle(name, ssid)
    val shortLabel: String get() = LumixCameraModel.shortBadge(name, ssid)

    companion object {
        const val DEFAULT_HOST = "192.168.54.1"
    }
}

object MultiCameraPolicy {
    const val AUTO_SWITCH_COOLDOWN_MS = 5_000L
    private val BSSID_REGEX = Regex("^[0-9a-f]{2}(:[0-9a-f]{2}){5}$")
    private val INVALID_BSSIDS = setOf("00:00:00:00:00:00", "02:00:00:00:00:00", "ff:ff:ff:ff:ff:ff")

    /** Derives a stable, RPA-immune profile key from serial, SSID, or fallback name. */
    fun cameraKey(serial: String?, ssid: String?, fallbackName: String? = null): String {
        val cleanSerial = normalizeSerial(serial)
        if (cleanSerial != null) return "ser:$cleanSerial"
        val cleanSsid = ssid?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
        if (cleanSsid != null) return "ssid:$cleanSsid"
        val cleanName = fallbackName?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: "DEFAULT"
        return "name:$cleanName"
    }

    fun normalizeSerial(serial: String?): String? {
        val cleaned = serial?.trim()?.uppercase()?.filter { it in '0'..'9' || it in 'A'..'F' }
        return cleaned?.takeIf { it.length >= 6 }
    }

    /** Validates and normalizes a unicast Wi-Fi AP BSSID (rejects placeholder/broadcast MACs). */
    fun normalizeBssid(bssid: String?): String? {
        val cleaned = bssid?.trim()?.lowercase() ?: return null
        if (!BSSID_REGEX.matches(cleaned)) return null
        if (cleaned in INVALID_BSSIDS) return null
        val firstOctet = cleaned.substring(0, 2).toIntOrNull(16) ?: return null
        if (firstOctet and 0x01 != 0) return null // multicast/broadcast
        return cleaned
    }

    /**
     * Merges a newly observed or updated camera into the saved list.
     * If a profile already matches by `id`, `serial`, or `ssid`, updates it in-place
     * (upgrading an `ssid:` key to `ser:` once BLE serial is discovered).
     */
    fun upsert(existing: List<CameraProfile>, incoming: CameraProfile): Pair<List<CameraProfile>, CameraProfile> {
        val normSerial = normalizeSerial(incoming.serial)
        val normSsid = incoming.ssid?.trim()?.takeIf { it.isNotEmpty() }
        val normBssid = normalizeBssid(incoming.bssid)
        val normFreq = incoming.frequencyMhz?.takeIf { it in 2400..7125 }
        val matchIdx = existing.indexOfFirst { cur ->
            cur.id == incoming.id ||
                (normSerial != null && normalizeSerial(cur.serial) == normSerial) ||
                (normSsid != null && cur.ssid?.equals(normSsid, ignoreCase = true) == true)
        }
        if (matchIdx < 0) {
            val canonical = incoming.copy(
                id = cameraKey(normSerial, normSsid, incoming.name),
                serial = normSerial,
                ssid = normSsid,
                bssid = normBssid,
                frequencyMhz = normFreq,
            )
            return (existing + canonical) to canonical
        }
        val prev = existing[matchIdx]
        val mergedSerial = normSerial ?: prev.serial
        val mergedSsid = normSsid ?: prev.ssid
        val mergedName = incoming.name.trim().ifEmpty { prev.name }
        val mergedId = cameraKey(mergedSerial, mergedSsid, mergedName)
        val merged = prev.copy(
            id = mergedId,
            name = mergedName,
            serial = mergedSerial,
            ssid = mergedSsid,
            host = incoming.host.ifBlank { prev.host },
            paired = prev.paired || incoming.paired,
            lastSeenMs = maxOf(prev.lastSeenMs, incoming.lastSeenMs),
            bssid = normBssid ?: prev.bssid,
            frequencyMhz = normFreq ?: prev.frequencyMhz,
        )
        val next = existing.toMutableList().apply { set(matchIdx, merged) }
        return next to merged
    }

    /** Removes a camera and picks the next active camera ID (most recently seen remaining, or null). */
    fun remove(existing: List<CameraProfile>, idToRemove: String, activeId: String?): Pair<List<CameraProfile>, String?> {
        val remaining = existing.filterNot { it.id == idToRemove }
        val nextActive = if (activeId == idToRemove) {
            remaining.maxByOrNull { it.lastSeenMs }?.id
        } else {
            activeId?.takeIf { id -> remaining.any { it.id == id } } ?: remaining.firstOrNull()?.id
        }
        return remaining to nextActive
    }

    /** Sorts switcher list: active camera first, then most recently seen descending, then name. */
    fun sortForSwitcher(cameras: List<CameraProfile>, activeId: String?): List<CameraProfile> =
        cameras.sortedWith(
            compareByDescending<CameraProfile> { it.id == activeId }
                .thenByDescending { it.lastSeenMs }
                .thenBy { it.displayName.lowercase() },
        )

    /**
     * Safety gate for automatic camera switching when another paired LUMIX powers on nearby.
     * Never hijacks an active Wi-Fi transfer, live BLE handshake, or running shutter sequence.
     */
    fun shouldAutoSwitch(
        autoSwitchEnabled: Boolean,
        activeCameraId: String?,
        detectedCameraId: String?,
        pairedCameraIds: Set<String>,
        bleActiveOrBusy: Boolean,
        wifiActiveOrBusy: Boolean,
        transferActive: Boolean,
        shutterActive: Boolean,
        lastSwitchMs: Long,
        nowMs: Long,
    ): Boolean {
        if (!autoSwitchEnabled) return false
        if (detectedCameraId.isNullOrBlank()) return false
        if (detectedCameraId !in pairedCameraIds) return false
        if (detectedCameraId == activeCameraId) return false
        if (bleActiveOrBusy || wifiActiveOrBusy || transferActive || shutterActive) return false
        if (lastSwitchMs > 0L && (nowMs - lastSwitchMs) < AUTO_SWITCH_COOLDOWN_MS) return false
        return true
    }
}
