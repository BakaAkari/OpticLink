package io.github.bakaakari.lumixlink

import android.content.Context
import androidx.core.content.edit
import io.github.bakaakari.lumixlink.protocol.CameraProfile
import io.github.bakaakari.lumixlink.protocol.CullFlag
import io.github.bakaakari.lumixlink.protocol.LumixBleProtocol.toHex
import io.github.bakaakari.lumixlink.protocol.MultiCameraPolicy
import io.github.bakaakari.lumixlink.protocol.PhotoCulling
import io.github.bakaakari.lumixlink.protocol.ShutterEngine
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("lumixlink", Context.MODE_PRIVATE)

    /** Stable 6-byte client seed shared by the BLE MEI0 id and the Wi-Fi UDN. */
    val clientSeed: ByteArray
        get() {
            val hex = sp.getString("seed", null)
            if (hex != null && hex.length == 12) return hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            val seed = ByteArray(6).also { SecureRandom().nextBytes(it) }
            sp.edit { putString("seed", seed.toHex()) }
            return seed
        }

    var deviceName: String
        get() = sp.getString("deviceName", DEFAULT_NAME) ?: DEFAULT_NAME
        set(v) = sp.edit { putString("deviceName", v) }

    var lastSsid: String?
        get() = sp.getString("ssid", null)
        set(v) = sp.edit { putString("ssid", v) }

    var lastPassword: String?
        get() = SecureStore.decrypt(sp.getString("password", null))
        set(v) = sp.edit { putString("password", v?.let(SecureStore::encrypt)) }

    var lastHost: String
        get() = sp.getString("host", DEFAULT_HOST) ?: DEFAULT_HOST
        set(v) = sp.edit { putString("host", v) }

    var paired: Boolean
        get() = sp.getBoolean("paired", false)
        set(v) = sp.edit { putBoolean("paired", v) }

    var backgroundSync: Boolean
        get() = sp.getBoolean("bgSync", false)
        set(v) = sp.edit { putBoolean("bgSync", v) }

    var offlineGpsTrack: Boolean
        get() = sp.getBoolean("offlineGpsTrack", false)
        set(v) = sp.edit { putBoolean("offlineGpsTrack", v) }

    var autoSwitchCamera: Boolean
        get() = sp.getBoolean("autoSwitchCamera", true)
        set(v) = sp.edit { putBoolean("autoSwitchCamera", v) }

    var activeCameraId: String?
        get() = sp.getString("activeCameraId", null)
        set(v) = sp.edit { putString("activeCameraId", v) }

    // ---- Multi-camera profile store --------------------------------------------------------

    fun loadCameras(): List<CameraProfile> {
        val raw = sp.getString("cameras_json", null)
        if (raw != null) {
            return parseCameras(raw)
        }
        // Migrate legacy single-camera prefs once if any exist.
        val legacySsid = lastSsid?.takeIf { it.isNotBlank() }
        if (legacySsid != null || paired) {
            val id = MultiCameraPolicy.cameraKey(null, legacySsid, "LUMIX DC-TX3")
            val migrated = CameraProfile(
                id = id,
                name = legacySsid ?: "LUMIX DC-TX3",
                serial = null,
                ssid = legacySsid,
                host = lastHost,
                paired = paired,
                lastSeenMs = System.currentTimeMillis(),
            )
            saveCameras(listOf(migrated))
            lastPassword?.let { setCameraPassword(id, it) }
            activeCameraId = id
            return listOf(migrated)
        }
        return emptyList()
    }

    fun saveCameras(cameras: List<CameraProfile>) {
        val arr = JSONArray()
        for (c in cameras) {
            arr.put(
                JSONObject().apply {
                    put("id", c.id)
                    put("name", c.name)
                    if (c.serial != null) put("serial", c.serial)
                    if (c.ssid != null) put("ssid", c.ssid)
                    put("host", c.host)
                    put("paired", c.paired)
                    put("lastSeenMs", c.lastSeenMs)
                    if (c.bssid != null) put("bssid", c.bssid)
                    if (c.frequencyMhz != null) put("frequencyMhz", c.frequencyMhz)
                },
            )
        }
        sp.edit { putString("cameras_json", arr.toString()) }
    }

    private fun parseCameras(raw: String): List<CameraProfile> = runCatching {
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id").takeIf { it.isNotBlank() } ?: continue
                val freq = if (o.has("frequencyMhz")) o.optInt("frequencyMhz", 0).takeIf { it in 2400..7125 } else null
                add(
                    CameraProfile(
                        id = id,
                        name = o.optString("name", "LUMIX"),
                        serial = o.optString("serial").takeIf { it.isNotBlank() },
                        ssid = o.optString("ssid").takeIf { it.isNotBlank() },
                        host = o.optString("host", DEFAULT_HOST).ifBlank { DEFAULT_HOST },
                        paired = o.optBoolean("paired", false),
                        lastSeenMs = o.optLong("lastSeenMs", 0L),
                        bssid = MultiCameraPolicy.normalizeBssid(o.optString("bssid").takeIf { it.isNotBlank() }),
                        frequencyMhz = freq,
                    ),
                )
            }
        }
    }.getOrDefault(emptyList())

    private fun pwKey(cameraId: String): String = "cam_pw_${cameraId.hashCode().toUInt().toString(16)}"

    fun getCameraPassword(cameraId: String): String? =
        SecureStore.decrypt(sp.getString(pwKey(cameraId), null))

    fun setCameraPassword(cameraId: String, password: String?) {
        sp.edit {
            if (password.isNullOrEmpty()) remove(pwKey(cameraId))
            else putString(pwKey(cameraId), SecureStore.encrypt(password))
        }
    }

    fun removeCameraPassword(cameraId: String) = sp.edit { remove(pwKey(cameraId)) }

    // ---- Pro Shutter remembered settings ---------------------------------------------------

    var proMode: ShutterEngine.Mode
        get() = runCatching { ShutterEngine.Mode.valueOf(sp.getString("pro_mode", "SINGLE") ?: "SINGLE") }
            .getOrDefault(ShutterEngine.Mode.SINGLE)
        set(v) = sp.edit { putString("pro_mode", v.name) }

    var proTimerSec: Int
        get() = sp.getInt("pro_timer", 2).coerceIn(1, ShutterEngine.MAX_DELAY_SEC)
        set(v) = sp.edit { putInt("pro_timer", v) }

    var proBulbDelaySec: Int
        get() = sp.getInt("pro_bulb_delay", 2).coerceIn(0, ShutterEngine.MAX_DELAY_SEC)
        set(v) = sp.edit { putInt("pro_bulb_delay", v) }

    var proBulbSec: Int
        get() = sp.getInt("pro_bulb", 30).coerceIn(1, ShutterEngine.MAX_EXPOSURE_SEC)
        set(v) = sp.edit { putInt("pro_bulb", v) }

    var proIntervalSec: Int
        get() = sp.getInt("pro_interval", 5).coerceIn(ShutterEngine.MIN_INTERVAL_SEC, ShutterEngine.MAX_INTERVAL_SEC)
        set(v) = sp.edit { putInt("pro_interval", v) }

    var proIntervalBulbSec: Int
        get() = sp.getInt("pro_interval_bulb", 0).coerceIn(0, ShutterEngine.MAX_INTERVAL_SEC - ShutterEngine.INTERVAL_PAD_SEC)
        set(v) = sp.edit { putInt("pro_interval_bulb", v) }

    var proShotCount: Int
        get() = sp.getInt("pro_shots", 30).coerceIn(0, ShutterEngine.MAX_SHOTS)
        set(v) = sp.edit { putInt("pro_shots", v) }

    // ---- Photo Culling (Pick / Reject) -----------------------------------------------------

    var cullFlags: Map<String, CullFlag>
        get() = PhotoCulling.decode(sp.getString("cull_flags", null))
        set(v) = sp.edit { putString("cull_flags", PhotoCulling.encode(v)) }

    // ---- Transfers -------------------------------------------------------------------------

    var importedKeys: Set<String>
        get() = sp.getStringSet("imported", emptySet()) ?: emptySet()
        set(v) = sp.edit { putStringSet("imported", v) }

    var downloadedIds: Set<String>
        get() = sp.getStringSet("downloaded", emptySet()) ?: emptySet()
        set(v) = sp.edit { putStringSet("downloaded", v) }

    fun markDownloaded(id: String) {
        val next = HashSet(downloadedIds).apply { add(id) }
        downloadedIds = next
    }

    companion object {
        const val DEFAULT_NAME = "LumixLink"
        const val DEFAULT_HOST = "192.168.54.1"
        const val TAG = "LumixLink"
    }
}
