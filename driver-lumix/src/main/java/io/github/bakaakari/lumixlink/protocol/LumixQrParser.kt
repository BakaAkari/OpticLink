package io.github.bakaakari.lumixlink.protocol

import java.net.URLDecoder
import org.json.JSONObject

/**
 * Parsed Wi-Fi pairing credentials extracted from a Lumix / camera screen QR code.
 */
data class LumixQrCredentials(
    val ssid: String,
    val password: String,
    val host: String? = null,
    val security: String? = null,
)

/**
 * Pure-Kotlin parser for camera Wi-Fi QR codes displayed by Panasonic Lumix bodies
 * (Image App / LUMIX Sync) as well as standard ZXing `WIFI:` QR strings.
 *
 * Supported payload formats:
 * 1. Standard Wi-Fi QR: `WIFI:T:WPA;S:TX3-9894E1;P:12345678;;` (with RFC/ZXing escaping)
 * 2. Vendor-prefixed / key-value strings: `S:TX3-9894E1;P:12345678;`, `W01:S:...;P:...`,
 *    `P01:S:...;P:...`, `SSID=TX3-9894E1;PASS=12345678`, `SSID:TX3-9894E1\nPASS:12345678`
 * 3. URL query / fragment params: `http://...?ssid=TX3-9894E1&pass=12345678`
 * 4. JSON payload: `{"ssid":"TX3-9894E1","password":"..."}`
 * 5. Raw positional 2-line / CSV format when a token matches a Lumix SSID (e.g. `TX3-9894E1\n12345678`)
 */
object LumixQrParser {

    private val IPV4_REGEX = Regex("""^\d{1,3}(?:\.\d{1,3}){3}$""")
    private val LUMIX_SSID_REGEX = Regex(
        """^(?i)(TX[123]|DC-[A-Z0-9]+|DMC-[A-Z0-9]+|LUMIX|ZS\d{2,3}|TZ\d{2,3}|LX\d+|FZ\d+|G[HFX]?\d+[A-Z0-9]*|S[159][A-Z0-9]*)-[A-F0-9]{4,12}$""",
    )
    private val VENDOR_PREFIX_REGEX = Regex("""^(?i)(WIFI|W\d{2}|P\d{2}|LUMIX|PANASONIC):""")

    fun parse(raw: String?): LumixQrCredentials? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null

        // 1. Standard WIFI: QR code
        if (text.startsWith("WIFI:", ignoreCase = true)) {
            parseWifiScheme(text.substring(5))?.let { return it }
        }

        // 2. JSON object
        if (text.startsWith("{") && text.endsWith("}")) {
            parseJson(text)?.let { return it }
        }

        // 3. URL with query / fragment parameters (rejects plain manual URLs with no SSID)
        if (text.startsWith("http://", ignoreCase = true) ||
            text.startsWith("https://", ignoreCase = true) ||
            text.contains("://")
        ) {
            return parseUrl(text)
        }

        // 4. Vendor-prefixed or generic key-value pairs (semicolon / ampersand / comma / newline)
        val stripped = VENDOR_PREFIX_REGEX.replaceFirst(text, "")
        parseKeyValue(stripped)?.let { return it }

        // 5. Positional fallback (e.g., "TX3-9894E1\n12345678" or CSV containing a Lumix SSID)
        return parsePositional(text)
    }

    private fun parseWifiScheme(body: String): LumixQrCredentials? {
        val tokens = splitEscaped(body, ';')
        var ssid: String? = null
        var password = ""
        var security: String? = null
        var host: String? = null

        for (token in tokens) {
            if (token.isEmpty()) continue
            val colon = indexOfUnescaped(token, ':')
            if (colon <= 0) continue
            val key = token.substring(0, colon).trim().uppercase()
            val value = unescapeWifi(token.substring(colon + 1))
            when (key) {
                "S", "SSID" -> if (value.isNotEmpty()) ssid = value
                "P", "PASS", "PASSWORD", "PWD", "PW", "KEY", "PSK" -> password = value
                "T", "TYPE", "SEC" -> security = value
                "IP", "HOST" -> if (IPV4_REGEX.matches(value.trim())) host = value.trim()
            }
        }
        val finalSsid = ssid?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return LumixQrCredentials(
            ssid = finalSsid,
            password = password,
            host = host,
            security = security,
        )
    }

    private fun parseJson(text: String): LumixQrCredentials? {
        val obj = runCatching { JSONObject(text) }.getOrNull() ?: return null
        val map = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = obj.optString(k, "").trim()
            if (v.isNotEmpty()) map[k.lowercase()] = v
        }
        return fromMap(map)
    }

    private fun parseUrl(text: String): LumixQrCredentials? {
        val queryPart = buildString {
            val qIdx = text.indexOf('?')
            if (qIdx >= 0) {
                val hIdx = text.indexOf('#', qIdx + 1)
                append(if (hIdx >= 0) text.substring(qIdx + 1, hIdx) else text.substring(qIdx + 1))
            }
            val hIdx = text.indexOf('#')
            if (hIdx >= 0) {
                if (isNotEmpty()) append('&')
                append(text.substring(hIdx + 1))
            }
        }
        if (queryPart.isBlank()) return null

        val map = LinkedHashMap<String, String>()
        for (pair in queryPart.split('&', ';')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val key = decodeUrl(pair.substring(0, eq)).trim().lowercase()
            val value = decodeUrl(pair.substring(eq + 1))
            if (key.isNotEmpty()) map[key] = value
        }
        return fromMap(map)
    }

    private fun parseKeyValue(text: String): LumixQrCredentials? {
        val delimiter = when {
            text.contains(';') -> ';'
            text.contains('\n') || text.contains('\r') -> '\n'
            text.contains('&') -> '&'
            text.contains(',') -> ','
            else -> return null
        }
        val parts = if (delimiter == ';') splitEscaped(text, ';') else text.split(delimiter, '\r')
        val map = LinkedHashMap<String, String>()
        for (rawPart in parts) {
            val part = rawPart.trim()
            if (part.isEmpty()) continue
            val sep = part.indexOf('=').takeIf { it > 0 } ?: indexOfUnescaped(part, ':')
            if (sep <= 0) continue
            val key = part.substring(0, sep).trim().lowercase()
            val value = unescapeWifi(part.substring(sep + 1).trim())
            if (key.isNotEmpty()) map[key] = value
        }
        return fromMap(map)
    }

    private fun parsePositional(text: String): LumixQrCredentials? {
        val tokens = text.split('\n', '\r', ',', '\t')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null

        val ssidIdx = tokens.indexOfFirst { tok ->
            LUMIX_SSID_REGEX.matches(tok) || LumixCameraModel.identify(tok) != null
        }
        if (ssidIdx < 0) return null

        val ssid = tokens[ssidIdx]
        val password = tokens.getOrNull(ssidIdx + 1)
            ?.takeUnless { IPV4_REGEX.matches(it) }
            .orEmpty()
        val host = tokens.firstOrNull { IPV4_REGEX.matches(it) }
        return LumixQrCredentials(ssid = ssid, password = password, host = host)
    }

    private fun fromMap(map: Map<String, String>): LumixQrCredentials? {
        val ssid = listOf("ssid", "s", "name", "ap", "network")
            .firstNotNullOfOrNull { k -> map[k]?.trim()?.takeIf { it.isNotEmpty() } }
            ?: return null
        val password = listOf("password", "pass", "pwd", "pw", "key", "psk", "p")
            .firstNotNullOfOrNull { k -> map[k] }
            .orEmpty()
        val host = listOf("host", "ip")
            .firstNotNullOfOrNull { k -> map[k]?.trim()?.takeIf { IPV4_REGEX.matches(it) } }
        val security = listOf("t", "type", "sec", "security")
            .firstNotNullOfOrNull { k -> map[k]?.trim()?.takeIf { it.isNotEmpty() } }
        return LumixQrCredentials(ssid = ssid, password = password, host = host, security = security)
    }

    private fun splitEscaped(input: String, delimiter: Char): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var escaped = false
        for (ch in input) {
            if (escaped) {
                sb.append('\\').append(ch)
                escaped = false
            } else if (ch == '\\') {
                escaped = true
            } else if (ch == delimiter) {
                out.add(sb.toString())
                sb.setLength(0)
            } else {
                sb.append(ch)
            }
        }
        if (escaped) sb.append('\\')
        if (sb.isNotEmpty()) out.add(sb.toString())
        return out
    }

    private fun indexOfUnescaped(input: String, target: Char): Int {
        var escaped = false
        for (i in input.indices) {
            val ch = input[i]
            if (escaped) {
                escaped = false
            } else if (ch == '\\') {
                escaped = true
            } else if (ch == target) {
                return i
            }
        }
        return -1
    }

    private fun unescapeWifi(value: String): String {
        if (!value.contains('\\')) return value
        val sb = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '\\' && i + 1 < value.length) {
                val next = value[i + 1]
                if (next == '\\' || next == ';' || next == ',' || next == ':' || next == '"') {
                    sb.append(next)
                    i += 2
                    continue
                }
            }
            sb.append(ch)
            i++
        }
        return sb.toString()
    }

    private fun decodeUrl(s: String): String =
        runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
}
