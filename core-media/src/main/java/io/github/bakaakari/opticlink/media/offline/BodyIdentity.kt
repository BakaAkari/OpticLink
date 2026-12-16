package io.github.bakaakari.opticlink.media.offline

import java.util.Locale

sealed class BodyResolution {
    data class Safe(val bodyKey: String, val label: String) : BodyResolution()
    data class Unsafe(val reason: UnsafeReason) : BodyResolution()
}

enum class UnsafeReason {
    /** The camera did not say who it is. */
    NO_IDENTITY,

    /** Only a model name ("DC-TX3"), shared by every unit. */
    GENERIC_NAME,

    /** Two sources name different bodies. */
    CONFLICT,
}

/**
 * Decides whether a live link can be pinned to exactly one physical body. Anything short of
 * that is [BodyResolution.Unsafe], and the engine then never downloads on its own.
 */
object BodyIdentity {
    const val LUMIX_PREFIX = "lumix:"
    const val FUJI_PREFIX = "fuji:"

    /** Panasonic per-unit names end in a hex unit suffix: `TX3-9894E1`, `S5M2X-123456`. */
    private val UNIT_NAME = Regex("^[A-Z0-9][A-Z0-9_-]*-[0-9A-F]{4,}$")
    private val MAC = Regex("^([0-9A-F]{2}:){5}[0-9A-F]{2}$")

    fun normalizeName(raw: String?): String? =
        raw?.trim()?.removeSurrounding("\"")?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

    fun isUnitName(raw: String?): Boolean = normalizeName(raw)?.let(UNIT_NAME::matches) == true

    /**
     * [friendlyName] comes from the camera's UPnP description, [grantedName] from its `req_acc`
     * reply; both are the camera speaking for itself. [joinedSsid] is the SoftAP the phone joined
     * and only counts when it looks like a unit name (some paths report a model name there).
     */
    fun lumix(friendlyName: String?, grantedName: String?, joinedSsid: String?): BodyResolution {
        val reported = listOfNotNull(normalizeName(friendlyName), normalizeName(grantedName))
        if (reported.isEmpty()) return BodyResolution.Unsafe(UnsafeReason.NO_IDENTITY)
        val units = reported.filter(UNIT_NAME::matches)
        val primary = units.firstOrNull() ?: return BodyResolution.Unsafe(UnsafeReason.GENERIC_NAME)
        if (units.any { it != primary }) return BodyResolution.Unsafe(UnsafeReason.CONFLICT)
        val ssid = normalizeName(joinedSsid)
        if (ssid != null && UNIT_NAME.matches(ssid) && ssid != primary) return BodyResolution.Unsafe(UnsafeReason.CONFLICT)
        return BodyResolution.Safe(LUMIX_PREFIX + primary, primary)
    }

    /** Offline: the body a saved Lumix profile stands for, when its SSID or name is a unit name. */
    fun lumixKeyForProfile(ssid: String?, name: String?): String? =
        listOf(ssid, name).firstNotNullOfOrNull { normalizeName(it)?.takeIf(UNIT_NAME::matches) }?.let { LUMIX_PREFIX + it }

    /** Fuji bodies are known by their Bluetooth address, which is also baked into every picture key. */
    fun fuji(address: String?, cameraName: String?): BodyResolution {
        val mac = normalizeMac(address) ?: return BodyResolution.Unsafe(UnsafeReason.NO_IDENTITY)
        val label = cameraName?.trim()?.takeIf { it.isNotEmpty() } ?: "FUJIFILM"
        return BodyResolution.Safe(FUJI_PREFIX + mac, label)
    }

    fun normalizeMac(address: String?): String? =
        address?.trim()?.uppercase(Locale.ROOT)?.takeIf(MAC::matches)

    /** Fuji keys are `address|captureDate|filename`; one from another body never matches. */
    fun fujiKeyBelongs(key: String, address: String?): Boolean {
        val mac = normalizeMac(address) ?: return false
        return key.substringBefore('|').equals(mac, ignoreCase = true)
    }
}

/** Per-body MediaStore folders. */
object BodyAlbum {
    /** Below the legacy shared `DCIM/LumixLink` album, so existing gallery filters still match. */
    fun lumixRelativeDir(label: String): String = "DCIM/LumixLink/${sanitize(label)}/"

    fun sanitize(label: String): String =
        label.trim().replace(Regex("[^A-Za-z0-9._ -]"), "_").trim('.', ' ').take(48).ifBlank { "Camera" }

    /** MediaStore reports RELATIVE_PATH with a trailing slash; callers may pass either form. */
    fun normalizeDir(dir: String?): String = dir.orEmpty().trim().trim('/').lowercase(Locale.ROOT)
}
