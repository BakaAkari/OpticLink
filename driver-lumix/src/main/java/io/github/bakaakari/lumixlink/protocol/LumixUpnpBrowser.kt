package io.github.bakaakari.lumixlink.protocol

import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import javax.xml.parsers.DocumentBuilderFactory

enum class MediaKind { JPG, RAW, RAW_JPG, VIDEO }

data class MediaItem(
    val id: String,
    val title: String,
    val date: String?,
    val thumbUrl: String?,
    val largeUrl: String?,
    val originalUrl: String?,
    val originalSize: Long,
    val rawUrl: String?,
    val rawSize: Long,
    val isVideo: Boolean,
) {
    val kind: MediaKind
        get() = when {
            isVideo -> MediaKind.VIDEO
            rawUrl != null && originalUrl != null -> MediaKind.RAW_JPG
            rawUrl != null -> MediaKind.RAW
            else -> MediaKind.JPG
        }
    val hasJpg: Boolean get() = !isVideo && originalUrl != null
    val hasRaw: Boolean get() = rawUrl != null
}

data class BrowseResult(val items: List<MediaItem>, val numberReturned: Int, val totalMatches: Int)

data class UpnpDeviceDescription(
    val modelNumber: String?,
    val friendlyName: String?,
    val firmVersion: String?,
)

class DirectoryUnavailable : IOException("CDS Browse 701: no such object")

/** UPnP ContentDirectory browser & device descriptor for the camera's port 60606. */
class LumixUpnpBrowser(
    val host: String,
    val port: Int = DEFAULT_PORT,
    private val opener: UrlOpener = UrlOpener.DEFAULT,
    private val log: (String) -> Unit = {},
    private val timeoutMs: Int = 8000,
) {
    /**
     * Fetches `http://$host:$port/Lumix/Server0/ddd` for exact marketing model (`DC-TX3`),
     * friendly name (`TX3-9894E1`), and firmware version (`1.00`).
     */
    fun fetchDeviceDescription(): UpnpDeviceDescription? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("http://$host:$port/Lumix/Server0/ddd")
            conn = (opener.open(url) as HttpURLConnection).apply {
                connectTimeout = minOf(timeoutMs, 2500)
                readTimeout = minOf(timeoutMs, 2500)
                useCaches = false
                setRequestProperty("Accept", "text/xml")
                setRequestProperty("Connection", "close")
            }
            if (conn.responseCode !in 200..299) return null
            val xml = conn.inputStream?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
            val desc = parseDeviceDescription(xml)
            if (desc != null) {
                log("UPnP ddd ← model=${desc.modelNumber} name=${desc.friendlyName} fw=${desc.firmVersion}")
            }
            desc
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Best-effort Image App style UPnP event subscription (e.g. `/Server0/CMS_event`).
     * Returns the assigned `SID` header if accepted.
     */
    fun subscribeEvent(path: String = "/Server0/CMS_event"): String? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("http://$host:$port$path")
            conn = (opener.open(url) as HttpURLConnection).apply {
                connectTimeout = minOf(timeoutMs, 2500)
                readTimeout = minOf(timeoutMs, 2500)
                requestMethod = "SUBSCRIBE"
                useCaches = false
                setRequestProperty("NT", "upnp:event")
                setRequestProperty("TIMEOUT", "Second-300")
                setRequestProperty("CALLBACK", "<http://127.0.0.1:8080/event>")
                setRequestProperty("Connection", "close")
            }
            if (conn.responseCode !in 200..299) return null
            val sid = conn.getHeaderField("SID")
            log("UPnP SUBSCRIBE $path ← 200 SID=$sid")
            sid
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    fun browse(start: Int, count: Int, objectId: String = "0"): BrowseResult {
        val url = URL("http://$host:$port/Server0/CDS_control")
        val conn = opener.open(url) as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
        conn.setRequestProperty("Accept", "text/xml")
        conn.setRequestProperty("SOAPAction", "\"urn:schemas-upnp-org:service:ContentDirectory:1#Browse\"")
        conn.setRequestProperty("Connection", "close")
        try {
            val body = soapBody(objectId, start, count).toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(body.size)
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val text = (if (code >= 400) conn.errorStream else conn.inputStream)?.use { String(it.readBytes(), Charsets.UTF_8) } ?: ""
            if (code == 500 && parseUpnpErrorCode(text) == UPNP_ERR_NO_SUCH_OBJECT) {
                log("UPnP Browse start=$start count=$count ← 500/701 (directory unavailable)")
                throw DirectoryUnavailable()
            }
            if (code == 403) {
                throw IOException("CDS Browse HTTP 403 (camera session expired)")
            }
            if (code !in 200..299) throw IOException("CDS Browse HTTP $code")
            val result = parseSoapResponse(text)
            if (result.numberReturned != result.items.size || result.totalMatches < result.numberReturned ||
                result.numberReturned > count || (result.numberReturned > 0 && start > result.totalMatches - result.numberReturned))
                throw IOException("Inconsistent CDS directory counts")
            log("UPnP Browse start=$start count=$count ← ${result.numberReturned}/${result.totalMatches}")
            return result
        } finally {
            conn.disconnect()
        }
    }

    fun totalCount(): Int = browse(0, 1).totalMatches

    /** Page [pageIndex] counted from the newest end, newest item first. */
    fun newestPage(total: Int, pageIndex: Int, pageSize: Int = PAGE_SIZE): List<MediaItem> {
        val range = pageRange(total, pageIndex, pageSize) ?: return emptyList()
        return browse(range.first, range.last - range.first + 1).items.reversed()
    }

    companion object {
        const val DEFAULT_PORT = 60606
        const val PAGE_SIZE = 50
        const val UPNP_ERR_NO_SUCH_OBJECT = 701

        /** Index range (inclusive, oldest-first numbering) of the tail-first page, or null past the end. */
        fun pageRange(total: Int, pageIndex: Int, pageSize: Int = PAGE_SIZE): IntRange? {
            if (total <= 0 || pageIndex < 0 || pageSize <= 0) return null
            val end = total - pageIndex * pageSize
            if (end <= 0) return null
            val start = maxOf(0, end - pageSize)
            return start until end
        }

        fun pageCount(total: Int, pageSize: Int = PAGE_SIZE): Int =
            if (total <= 0) 0 else (total + pageSize - 1) / pageSize

        fun soapBody(objectId: String, start: Int, count: Int): String = """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
<s:Body>
<u:Browse xmlns:u="urn:schemas-upnp-org:service:ContentDirectory:1" xmlns:pana="urn:schemas-panasonic-com:pana">
<ObjectID>$objectId</ObjectID>
<BrowseFlag>BrowseDirectChildren</BrowseFlag>
<Filter>*</Filter>
<StartingIndex>$start</StartingIndex>
<RequestedCount>$count</RequestedCount>
<SortCriteria></SortCriteria>
<pana:X_FromCP>LumixLink2.0</pana:X_FromCP>
</u:Browse>
</s:Body>
</s:Envelope>"""

        private fun tagText(xml: String, name: String): String? =
            Regex("<(?:\\w+:)?$name(?:\\s[^>]*)?>(.*?)</(?:\\w+:)?$name>", RegexOption.DOT_MATCHES_ALL)
                .find(xml)?.groupValues?.get(1)

        fun parseUpnpErrorCode(xml: String?): Int? {
            if (xml.isNullOrBlank()) return null
            return tagText(xml, "errorCode")?.trim()?.toIntOrNull()
        }

        fun parseDeviceDescription(xml: String?): UpnpDeviceDescription? {
            if (xml.isNullOrBlank()) return null
            val model = tagText(xml, "modelNumber")?.trim()?.takeIf { it.isNotEmpty() }
            val name = tagText(xml, "friendlyName")?.trim()?.takeIf { it.isNotEmpty() }
            val fw = tagText(xml, "X_FirmVersion")?.trim()?.takeIf { it.isNotEmpty() }
            if (model == null && name == null && fw == null) return null
            return UpnpDeviceDescription(modelNumber = model, friendlyName = name, firmVersion = fw)
        }

        fun unescapeXml(s: String): String = s
            .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
            .replace("&apos;", "'").replace("&amp;", "&")

        fun parseSoapResponse(xml: String): BrowseResult {
            val resultRaw = tagText(xml, "Result") ?: ""
            val didl = if (resultRaw.trimStart().startsWith("<")) resultRaw else unescapeXml(resultRaw)
            val items = if (didl.isBlank()) emptyList() else parseDidl(didl)
            val returned = tagText(xml, "NumberReturned")?.trim()?.toIntOrNull() ?: items.size
            val total = tagText(xml, "TotalMatches")?.trim()?.toIntOrNull()
                ?: throw IOException("CDS response missing TotalMatches")
            return BrowseResult(items, returned, total)
        }

        fun parseDidl(didl: String): List<MediaItem> {
            val factory = DocumentBuilderFactory.newInstance()
            factory.isNamespaceAware = false
            val doc = factory.newDocumentBuilder().parse(ByteArrayInputStream(didl.toByteArray(Charsets.UTF_8)))
            val nodes = doc.getElementsByTagName("item")
            val out = ArrayList<MediaItem>(nodes.length)
            for (i in 0 until nodes.length) {
                val el = nodes.item(i) as? Element ?: continue
                parseItem(el)?.let(out::add)
            }
            return out
        }

        private fun Element.childText(name: String): String? {
            val list = getElementsByTagName(name)
            return if (list.length > 0) list.item(0).textContent?.trim() else null
        }

        private val PANASONIC_PN = Regex("""PANASONIC\.COM_PN=([A-Z0-9_]+)""", RegexOption.IGNORE_CASE)
        private val DLNA_PN = Regex("""DLNA\.ORG_PN=([A-Z0-9_]+)""", RegexOption.IGNORE_CASE)

        private fun parseItem(el: Element): MediaItem? {
            val id = el.getAttribute("id").ifBlank { return null }
            val title = el.childText("dc:title") ?: id
            val date = el.childText("dc:date")
            var thumb: String? = null
            var large: String? = null
            var original: String? = null
            var originalSize = -1L
            var raw: String? = null
            var rawSize = -1L
            var video = false
            val resList = el.getElementsByTagName("res")
            for (j in 0 until resList.length) {
                val res = resList.item(j) as Element
                val url = res.textContent?.trim().orEmpty()
                if (url.isEmpty()) continue
                val info = res.getAttribute("protocolInfo")
                val mime = info.split(':').getOrNull(2).orEmpty()
                // TX3 advertises both JPEG_MED and CAM_LRGTN, and CAM_RAW_JPG is a JPEG.
                val pn = (PANASONIC_PN.find(info) ?: DLNA_PN.find(info))?.groupValues?.get(1).orEmpty().uppercase()
                val size = res.getAttribute("size").toLongOrNull() ?: -1L
                val isVideoRes = mime.startsWith("video/") || url.endsWith(".MP4", true) || url.endsWith(".MOV", true)
                when {
                    pn == "CAM_TN" || pn == "JPEG_TN" -> thumb = url
                    pn == "CAM_LRGTN" || pn == "JPEG_MED" || pn == "JPEG_SM" -> large = url
                    pn == "CAM_RAW_JPG" || pn == "CAM_FOCUS_SELECT_MP4" -> {
                        original = url
                        originalSize = size
                    }
                    pn.startsWith("CAM_RAW") || url.endsWith(".RW2", true) -> { raw = url; rawSize = size }
                    pn.contains("ORG") || isVideoRes || (pn.isEmpty() && mime.startsWith("image/")) -> {
                        if (original == null || isVideoRes) { original = url; originalSize = size }
                        if (isVideoRes) video = true
                    }
                }
            }
            if (el.childText("upnp:class")?.contains("videoItem") == true) video = true
            return MediaItem(id, title, date, thumb, large, original, originalSize, raw, rawSize, video)
        }
    }
}
