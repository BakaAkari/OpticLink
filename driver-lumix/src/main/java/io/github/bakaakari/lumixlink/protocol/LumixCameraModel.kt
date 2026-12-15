package io.github.bakaakari.lumixlink.protocol

/**
 * Recognizes Panasonic LUMIX camera bodies from BLE advertised names, Wi-Fi SSIDs,
 * or EXIF model strings, providing crisp display names and optical spec badges.
 */
data class LumixCameraSpec(
    val canonicalModel: String,
    val shortCode: String,
    val sensorLabel: String,
    val mountOrLens: String,
    val wifi24GhzOnly: Boolean = false,
)

object LumixCameraModel {
    /** Widened LUMIX BLE name regex supporting compact, M4/3, and L-Mount bodies. */
    val BLE_NAME_REGEX = Regex(
        "(?i)(lumix|dc-[a-z0-9]+|dmc-[a-z0-9]+|\\btx[123]\\b|\\bzs\\d{2,3}\\b|\\btz\\d{2,3}\\b|" +
            "\\bs[159](m2x?|m2|r|h|ii|iix)?\\b|\\bg9(m2|ii)?\\b|\\bgh[567](m2|s)?\\b|\\bgx[89]\\d?\\b|\\blx100\\w*\\b)"
    )

    private data class Matcher(val regex: Regex, val spec: LumixCameraSpec)

    private val MATCHERS = listOf(
        // Compact / Travel Zoom (1-inch & Leica DC Vario-Elmar — 2.4 GHz Wi-Fi)
        Matcher(
            Regex("(?i)(dc-)?(tx3|zs300|tz300)"),
            LumixCameraSpec("LUMIX DC-TX3", "TX3", "1\" MOS", "24-360mm", wifi24GhzOnly = true),
        ),
        Matcher(
            Regex("(?i)(dc-)?(tx2d?|zs200d?|tz200d?|tz202)"),
            LumixCameraSpec("LUMIX DC-TX2", "TX2", "1\" MOS", "24-360mm", wifi24GhzOnly = true),
        ),
        Matcher(
            Regex("(?i)(dmc-|dc-)?(tx1|zs100|tz100)"),
            LumixCameraSpec("LUMIX DMC-TX1", "TX1", "1\" MOS", "25-250mm", wifi24GhzOnly = true),
        ),
        Matcher(
            Regex("(?i)(dc-)?lx100m2"),
            LumixCameraSpec("LUMIX DC-LX100M2", "LX100 II", "M4/3", "24-75mm F1.7", wifi24GhzOnly = true),
        ),
        Matcher(
            Regex("(?i)(dc-)?fz1000(m?2)"),
            LumixCameraSpec("LUMIX DC-FZ1000 II", "FZ1000 II", "1\" MOS", "25-400mm", wifi24GhzOnly = true),
        ),

        // L-Mount Full Frame S Series
        Matcher(
            Regex("(?i)(dc-)?s5m2x|s5iix"),
            LumixCameraSpec("LUMIX DC-S5IIX", "S5IIX", "Full Frame", "L-Mount"),
        ),
        Matcher(
            Regex("(?i)(dc-)?s5m2|s5ii"),
            LumixCameraSpec("LUMIX DC-S5II", "S5II", "Full Frame", "L-Mount"),
        ),
        Matcher(
            Regex("(?i)(dc-)?s9\\b"),
            LumixCameraSpec("LUMIX DC-S9", "S9", "Full Frame", "L-Mount"),
        ),
        Matcher(
            Regex("(?i)(dc-)?s1rm?2|s1rii"),
            LumixCameraSpec("LUMIX DC-S1RII", "S1RII", "Full Frame", "L-Mount"),
        ),
        Matcher(
            Regex("(?i)(dc-)?s1r\\b"),
            LumixCameraSpec("LUMIX DC-S1R", "S1R", "Full Frame", "L-Mount"),
        ),
        Matcher(
            Regex("(?i)(dc-)?s1h\\b"),
            LumixCameraSpec("LUMIX DC-S1H", "S1H", "Full Frame", "L-Mount"),
        ),
        Matcher(
            Regex("(?i)(dc-)?s1\\b"),
            LumixCameraSpec("LUMIX DC-S1", "S1", "Full Frame", "L-Mount"),
        ),
        Matcher(
            Regex("(?i)(dc-)?s5\\b"),
            LumixCameraSpec("LUMIX DC-S5", "S5", "Full Frame", "L-Mount"),
        ),

        // Micro Four Thirds G / GH / GX Series
        Matcher(
            Regex("(?i)(dc-)?g9m2|g9ii"),
            LumixCameraSpec("LUMIX DC-G9II", "G9II", "M4/3", "MFT"),
        ),
        Matcher(
            Regex("(?i)(dc-)?g9\\b"),
            LumixCameraSpec("LUMIX DC-G9", "G9", "M4/3", "MFT"),
        ),
        Matcher(
            Regex("(?i)(dc-)?gh7\\b"),
            LumixCameraSpec("LUMIX DC-GH7", "GH7", "M4/3", "MFT"),
        ),
        Matcher(
            Regex("(?i)(dc-)?gh6\\b"),
            LumixCameraSpec("LUMIX DC-GH6", "GH6", "M4/3", "MFT"),
        ),
        Matcher(
            Regex("(?i)(dc-)?gh5m2|gh5ii"),
            LumixCameraSpec("LUMIX DC-GH5II", "GH5II", "M4/3", "MFT"),
        ),
        Matcher(
            Regex("(?i)(dc-)?gh5s\\b"),
            LumixCameraSpec("LUMIX DC-GH5S", "GH5S", "M4/3", "MFT"),
        ),
        Matcher(
            Regex("(?i)(dc-)?gh5\\b"),
            LumixCameraSpec("LUMIX DC-GH5", "GH5", "M4/3", "MFT"),
        ),
        Matcher(
            Regex("(?i)(dc-)?gx9\\b"),
            LumixCameraSpec("LUMIX DC-GX9", "GX9", "M4/3", "MFT", wifi24GhzOnly = true),
        ),
        Matcher(
            Regex("(?i)(dmc-|dc-)?gx8[05]\\b"),
            LumixCameraSpec("LUMIX DMC-GX85", "GX85", "M4/3", "MFT", wifi24GhzOnly = true),
        ),
        Matcher(
            Regex("(?i)(dc-)?g100d?\\b"),
            LumixCameraSpec("LUMIX DC-G100", "G100", "M4/3", "MFT", wifi24GhzOnly = true),
        ),
    )

    fun identify(raw: String?): LumixCameraSpec? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        // Strip common Panasonic SSID suffixes like "DC-S5M2-3A91C2"
        val normalized = text.replace('_', '-')
        return MATCHERS.firstOrNull { it.regex.containsMatchIn(normalized) }?.spec
    }

    fun identifyAny(vararg candidates: String?): LumixCameraSpec? {
        for (c in candidates) {
            identify(c)?.let { return it }
        }
        return null
    }

    fun isWifi24GhzOnly(vararg candidates: String?): Boolean =
        identifyAny(*candidates)?.wifi24GhzOnly == true

    fun displayTitle(name: String?, ssid: String? = null, fallback: String = "LUMIX Camera"): String {
        identifyAny(name, ssid)?.let { return it.canonicalModel }
        val cleanName = name?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanName != null) return cleanName
        val cleanSsid = ssid?.trim()?.takeIf { it.isNotEmpty() }
        return cleanSsid ?: fallback
    }

    fun shortBadge(name: String?, ssid: String? = null): String {
        identifyAny(name, ssid)?.let { return it.shortCode }
        val raw = (name ?: ssid)?.trim().orEmpty()
        if (raw.isEmpty()) return "LUMIX"
        return raw.removePrefix("LUMIX ").removePrefix("DC-").removePrefix("DMC-").take(10)
    }

    fun isLumixName(name: String?): Boolean = !name.isNullOrBlank() && BLE_NAME_REGEX.containsMatchIn(name)
}
