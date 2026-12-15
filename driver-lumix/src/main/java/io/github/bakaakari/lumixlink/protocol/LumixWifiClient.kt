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

enum class AccessResult { GRANTED, DENIED, TIMEOUT }

/**
 * Blocking `cam.cgi` client. Every call is an independent short HTTP request, so the
 * keep-alive loop never waits behind a download. Call from a background thread.
 */
class LumixWifiClient(
    val host: String,
    val port: Int = 80,
    private val opener: UrlOpener = UrlOpener.DEFAULT,
    private val log: (String) -> Unit = {},
    private val timeoutMs: Int = 4000,
) {
    val baseUrl: String get() = if (port == 80) "http://$host" else "http://$host:$port"

    /** Camera identifier returned in `req_acc` CSV (e.g. `ok,TX3-9894E1,upload,encrypted`). */
    @Volatile var lastGrantedCameraName: String? = null; private set

    fun cmd(query: String, quiet: Boolean = false): CamResponse {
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
            return resp
        } finally {
            conn.disconnect()
        }
    }

    private fun camcmd(value: String) = cmd("mode=camcmd&value=$value")

    /** Plain (non-BLE) pairing: polls until the camera user accepts or [timeoutMs] passes. */
    fun requestAccess(udn: String, name: String, timeoutMs: Long = 30_000, pollMs: Long = 700): AccessResult {
        val q = "mode=accctrl&type=req_acc&value=$udn&value2=${URLEncoder.encode(name, "UTF-8")}"
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val r = try { cmd(q) } catch (e: IOException) { log("req_acc I/O: ${e.message}"); null }
            if (r != null) {
                val body = r.body.trim()
                val res = r.result
                when {
                    res.contains("under_research") || body.contains("under_research") -> Unit
                    res == "ok" || body.startsWith("ok") -> {
                        lastGrantedCameraName = parseAccessCameraName(body)
                        return AccessResult.GRANTED
                    }
                    // Older bodies have no access control at all.
                    res == "err_non_support" -> return AccessResult.GRANTED
                    res.startsWith("err_reject") || res.startsWith("err_") -> return AccessResult.DENIED
                }
            }
            if (System.currentTimeMillis() >= deadline) return AccessResult.TIMEOUT
            Thread.sleep(pollMs)
        }
    }

    /**
     * Polls camera keep-alive state. Falls back to plain `mode=getstate` for `comm_proto_ver 2.0`
     * bodies (e.g. TX3 / TZ300 / Image App era) that reject `type=keep_alive`.
     */
    fun keepAlive(): CamState? {
        val primary = CamState.parse(cmd("mode=getstate&type=keep_alive", quiet = true).body)
        if (primary != null) return primary
        return CamState.parse(cmd("mode=getstate", quiet = true).body)
    }

    fun getState(): CamState? = CamState.parse(cmd("mode=getstate").body)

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

    fun startStream(udpPort: Int) = cmd("mode=startstream&value=$udpPort")

    /** Must always be sent when leaving live view, or the camera can wedge into err_busy. */
    fun stopStream() = cmd("mode=stopstream")

    companion object {
        private val MODEL_NAME = Regex("<modelname>(.*?)</modelname>", RegexOption.DOT_MATCHES_ALL)

        /** Extracts `TX3-9894E1` from plain-text replies like `ok,TX3-9894E1,upload,encrypted`. */
        fun parseAccessCameraName(body: String?): String? {
            val line = body?.trim()?.lineSequence()?.firstOrNull()?.trim().orEmpty()
            if (!line.startsWith("ok,", ignoreCase = true)) return null
            val name = line.split(',').getOrNull(1)?.trim()
            return name?.takeIf { it.isNotEmpty() && !it.equals("encrypted", true) && !it.equals("upload", true) }
        }

        /** Extracts `TZ300` from `<camrply>...<productinfo><modelname>TZ300</modelname></productinfo>...</camrply>`. */
        fun parseCapabilityModel(xml: String?): String? {
            if (xml.isNullOrBlank()) return null
            return MODEL_NAME.find(xml)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
        }
    }
}
