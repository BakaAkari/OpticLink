package io.github.bakaakari.lumixlink.protocol

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import java.net.URLEncoder

/**
 * Opens connections either through the camera's Android `Network` (`network::openConnection`,
 * which bypasses VPNs and mobile data) or through the process default (localhost mock).
 */
fun interface UrlOpener {
    fun open(url: URL): URLConnection

    companion object {
        val DEFAULT = UrlOpener { it.openConnection() }
    }
}

data class CamResponse(val code: Int, val body: String) {
    /** `<result>…</result>` for XML replies, or the first CSV token for plain-text replies. */
    val result: String
        get() = RESULT.find(body)?.groupValues?.get(1)?.trim() ?: body.trim().substringBefore(',').substringBefore('\n')
    val ok: Boolean get() = code in 200..299 && result == "ok"

    companion object {
        private val RESULT = Regex("<result>(.*?)</result>", RegexOption.DOT_MATCHES_ALL)
    }
}

data class CamState(
    val camMode: String?,
    val battery: String?,
    val remainCapacity: Int?,
    val recording: Boolean,
    val sdMemory: String?,
    val focalMm: Int?,
) {
    companion object {
        fun parse(xml: String): CamState? {
            if (!xml.contains("<state>") && !xml.contains("<cammode>")) return null
            fun tag(name: String) = Regex("<$name>(.*?)</$name>", RegexOption.DOT_MATCHES_ALL)
                .find(xml)?.groupValues?.get(1)?.trim()
            return CamState(
                camMode = tag("cammode"),
                battery = tag("batt"),
                remainCapacity = tag("remaincapacity")?.toIntOrNull(),
                recording = tag("rec") == "on",
                sdMemory = tag("sd_memory"),
                focalMm = tag("focal")?.toIntOrNull(),
            )
        }
    }
}

/** Outcome of a setsetting/getsetting round-trip; [value] is the body's read-back value. */
data class SettingResult(val type: String, val result: String, val value: String?) {
    val ok: Boolean get() = result == "ok"
    val supported: Boolean get() = result != "err_non_support" && !(result.startsWith("err_") && value == null)
}

enum class AccessResult { GRANTED, DENIED, WRONG_MODE, TIMEOUT }

/**
 * Blocking `cam.cgi` client with strict single-in-flight serialization.
 * Panasonic camera HTTP servers (e.g. DC-TX3 / TZ300) only handle one `cam.cgi` request at a
 * time and return `err_busy` or drop sockets on overlapping requests.
 */
class LumixWifiClient(
    val host: String,
    val port: Int = 80,
    private val opener: UrlOpener = UrlOpener.DEFAULT,
    private val log: (String) -> Unit = {},
    private val timeoutMs: Int = 4000,
) {
    private val httpLock = Any()

    val baseUrl: String get() = if (port == 80) "http://$host" else "http://$host:$port"

    /** Camera identifier returned in `req_acc` CSV (e.g. `ok,TX3-9894E1,remote,encrypted`). */
    @Volatile var lastGrantedCameraName: String? = null; private set

    /** Session mode returned in `req_acc` CSV (e.g. `remote` or `upload`). */
    @Volatile var lastGrantedMode: String? = null; private set

    fun cmd(query: String, quiet: Boolean = false): CamResponse = synchronized(httpLock) {
        val url = URL("$baseUrl/cam.cgi?$query")
        val conn = opener.open(url) as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.useCaches = false
        conn.setRequestProperty("Connection", "close")
        try {
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val body = stream?.use { String(it.readBytes(), Charsets.UTF_8) } ?: ""
            val resp = CamResponse(code, body)
            if (!quiet) log("HTTP → $query ← $code ${resp.result.take(60)}")
            resp
        } finally {
            conn.disconnect()
        }
    }

    private fun camcmd(value: String) = cmd("mode=camcmd&value=$value")

    /**
     * Polls `req_acc` until the camera grants `remote` access, rejects, reports `upload`-only
     * transfer mode (which closes port 80), or [timeoutMs] passes.
     * Uses fast initial polling ([pollMs], default 150ms) for the first 6 attempts so paired
     * cameras clear `ok_under_research_no_msg` immediately, then backs off to 450ms if waiting
     * for an interactive user confirmation tap on the camera LCD.
     */
    fun requestAccess(udn: String, name: String, timeoutMs: Long = 30_000, pollMs: Long = 150): AccessResult {
        val q = "mode=accctrl&type=req_acc&value=$udn&value2=${URLEncoder.encode(name, "UTF-8")}"
        val deadline = System.currentTimeMillis() + timeoutMs
        var attempt = 0
        while (true) {
            attempt++
            val r = try { cmd(q) } catch (e: IOException) { log("req_acc I/O: ${e.message}"); null }
            if (r != null) {
                val body = r.body.trim()
                val res = r.result
                parseAccessCameraName(body)?.let { lastGrantedCameraName = it }
                when {
                    res.contains("under_research") || body.contains("under_research") -> Unit
                    res == "ok" || body.startsWith("ok,", ignoreCase = true) || body.equals("ok", ignoreCase = true) -> {
                        val mode = parseAccessMode(body)
                        lastGrantedMode = mode
                        if (mode != null && mode.equals("upload", ignoreCase = true)) {
                            log("req_acc returned upload-only mode ($body); camera must be in Remote Shooting & View")
                            return AccessResult.WRONG_MODE
                        }
                        return AccessResult.GRANTED
                    }
                    // Older bodies have no access control at all.
                    res == "err_non_support" -> return AccessResult.GRANTED
                    res.startsWith("err_reject") || res.startsWith("err_") -> return AccessResult.DENIED
                }
            }
            if (System.currentTimeMillis() >= deadline) return AccessResult.TIMEOUT
            val sleepMs = if (attempt <= 6) pollMs else maxOf(pollMs, 450L)
            Thread.sleep(sleepMs)
        }
    }

    /**
     * Polls camera state and resets the 10–15s session authorization watchdog in one round-trip.
     * Plain `mode=getstate` works across both Image App (`comm_proto_ver 2.0`, e.g. DC-TX3)
     * and newer LUMIX Sync bodies, avoiding the wasted `type=keep_alive` round-trip.
     */
    fun keepAlive(): CamState? = CamState.parse(cmd("mode=getstate", quiet = true).body)

    fun getState(): CamState? = CamState.parse(cmd("mode=getstate").body)

    fun getContentInfo(): CamResponse = cmd("mode=get_content_info")

    fun setDeviceName(name: String): CamResponse =
        cmd("mode=setsetting&type=device_name&value=${URLEncoder.encode(name.take(32), "UTF-8")}")

    fun playMode() = camcmd("playmode")
    fun recMode() = camcmd("recmode")
    fun enableRawSend() = cmd("mode=setsetting&type=raw_img_send&value=enable")
    fun capability() = cmd("mode=getinfo&type=capability")
    fun curMenu() = cmd("mode=getinfo&type=curmenu")
    fun lens() = cmd("mode=getinfo&type=lens")
    fun powerOff() = camcmd("poweroff")

    fun capture() = camcmd("capture")
    fun captureCancel() = camcmd("capture_cancel")
    fun videoRecStart() = camcmd("video_recstart")
    fun videoRecStop() = camcmd("video_recstop")
    fun autoReviewUnlock() = camcmd("autoreviewunlock")

    enum class Zoom(val value: String) {
        TELE_NORMAL("tele-normal"), TELE_FAST("tele-fast"),
        WIDE_NORMAL("wide-normal"), WIDE_FAST("wide-fast"), STOP("zoomstop"),
    }

    fun zoom(z: Zoom) = camcmd(z.value)

    /** Touch AF on the camera's 0..1000 normalized grid. */
    fun touchAf(x: Int, y: Int) =
        cmd("mode=camctrl&type=touchaf&value=${x.coerceIn(0, 1000)}/${y.coerceIn(0, 1000)}")

    fun touchAfRelease() = camcmd("touchafrelease")

    fun setSetting(type: String, value: String) =
        cmd("mode=setsetting&type=$type&value=${URLEncoder.encode(value, "UTF-8")}")

    fun getSetting(type: String) = cmd("mode=getsetting&type=$type")

    /**
     * Writes a setting then reads it back so the UI shows what the body actually applied.
     * Image App bodies answer `err_non_support` for settings they do not expose remotely.
     */
    fun applySetting(type: String, value: String): SettingResult {
        val w = setSetting(type, value)
        if (!w.ok) return SettingResult(type, w.result, null)
        val r = runCatching { getSetting(type) }.getOrNull()
        return SettingResult(type, w.result, r?.takeIf { it.ok }?.let { parseSettingValue(it.body, type) })
    }

    fun readSetting(type: String): SettingResult {
        val r = getSetting(type)
        return SettingResult(type, r.result, parseSettingValue(r.body, type))
    }

    fun startStream(udpPort: Int) = cmd("mode=startstream&value=$udpPort")

    /** Must always be sent when leaving live view, or the camera can wedge into err_busy. */
    fun stopStream() = cmd("mode=stopstream")

    companion object {
        // Attribute order is not a contract. Never display another setting as confirmation.
        fun parseSettingValue(xml: String?, type: String): String? {
            if (xml.isNullOrBlank()) return null
            Regex("<settingvalue[^>]*?\\s${Regex.escape(type)}=\"([^\"]*)\"").find(xml)
                ?.let { return it.groupValues[1].trim().ifEmpty { null } }
            return Regex("<settingvalue>(.*?)</settingvalue>", RegexOption.DOT_MATCHES_ALL).find(xml)
                ?.groupValues?.get(1)?.trim()?.ifEmpty { null }
        }

        private val MODEL_NAME = Regex("<modelname>(.*?)</modelname>", RegexOption.DOT_MATCHES_ALL)
        private val TOTAL_CONTENT = Regex("<total_content_number>(\\d+)</total_content_number>")
        private val RESERVED_TOKENS = setOf("encrypted", "upload", "remote", "ok", "ok_under_research_no_msg")

        /**
         * Extracts `TX3-9894E1` from plain-text replies like `ok,TX3-9894E1,remote,encrypted`
         * or `ok_under_research_no_msg,TX3-9894E1,remote,encrypted`.
         */
        fun parseAccessCameraName(body: String?): String? {
            val line = body?.trim()?.lineSequence()?.firstOrNull()?.trim().orEmpty()
            if (!line.startsWith("ok", ignoreCase = true) || !line.contains(',')) return null
            val name = line.split(',').getOrNull(1)?.trim()
            return name?.takeIf { it.isNotEmpty() && it.lowercase() !in RESERVED_TOKENS }
        }

        /** Extracts the 3rd CSV token (`remote` or `upload`) from `ok,TX3-9894E1,remote,encrypted`. */
        fun parseAccessMode(body: String?): String? {
            val line = body?.trim()?.lineSequence()?.firstOrNull()?.trim().orEmpty()
            if (!line.startsWith("ok", ignoreCase = true) || !line.contains(',')) return null
            val tokens = line.split(',').map { it.trim() }
            val third = tokens.getOrNull(2)?.takeIf { it.isNotEmpty() } ?: return null
            return third.takeIf { !it.equals("encrypted", ignoreCase = true) }
        }

        /** Extracts `TZ300` from `<camrply>...<productinfo><modelname>TZ300</modelname></productinfo>...</camrply>`. */
        fun parseCapabilityModel(xml: String?): String? {
            if (xml.isNullOrBlank()) return null
            return MODEL_NAME.find(xml)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
        }

        /** Extracts total photo/video count from `mode=get_content_info`. */
        fun parseContentCount(xml: String?): Int? {
            if (xml.isNullOrBlank()) return null
            return TOTAL_CONTENT.find(xml)?.groupValues?.get(1)?.toIntOrNull()
        }
    }
}
