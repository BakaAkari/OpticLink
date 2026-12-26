package io.github.bakaakari.lumixlink.mock

import io.github.bakaakari.lumixlink.protocol.LumixBleProtocol.toHex
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.pow
import kotlin.random.Random

/** What the simulated sensor "sees", handed to the renderer for each live frame. */
data class MockViewState(
    val frame: Long,
    val zoom: Float,          // 0 = 24 mm … 1 = 360 mm
    val focalMm: Int,
    val afX: Int,             // 0..1000, or -1 when no touch AF point
    val afY: Int,
    val recording: Boolean,
    val flash: Boolean,       // a capture just happened
    val shots: Int,
)

/** Produces JPEG bytes; Android uses Bitmap/Canvas, JVM tests use [PlaceholderRenderer]. */
interface MockFrameRenderer {
    fun liveFrame(state: MockViewState): ByteArray
    fun photo(seed: Int, width: Int, height: Int, label: String): ByteArray
}

/** Minimal SOI … EOI byte blobs: enough for protocol tests, not a decodable picture. */
object PlaceholderRenderer : MockFrameRenderer {
    private fun jpeg(text: String, size: Int): ByteArray {
        val body = text.toByteArray()
        val out = ByteArray(maxOf(size, body.size + 4))
        out[0] = 0xFF.toByte(); out[1] = 0xD8.toByte()
        body.copyInto(out, 2)
        for (i in 2 + body.size until out.size - 2) out[i] = (i % 251).toByte().let { if (it == 0xFF.toByte()) 0 else it }
        out[out.size - 2] = 0xFF.toByte(); out[out.size - 1] = 0xD9.toByte()
        return out
    }

    override fun liveFrame(state: MockViewState) =
        jpeg("LV f=${state.frame} focal=${state.focalMm} af=${state.afX}/${state.afY} rec=${state.recording}", 2048)

    override fun photo(seed: Int, width: Int, height: Int, label: String) =
        jpeg("PHOTO $seed ${width}x$height $label", (width * height / 8).coerceIn(512, 600_000))
}

/**
 * Loopback DC-TX3 simulator: `cam.cgi`, UPnP `Server0/CDS_control`, `/Lumix/Server0/ddd`,
 * a media server with `Range`/`If-Range`, and a UDP MJPEG live view.
 */
class MockTx3Server(
    private val renderer: MockFrameRenderer = PlaceholderRenderer,
    initialPhotos: Int = 24,
    private val accessPolls: Int = 2,
    private val fps: Int = 15,
    private val accessMode: String = "remote",
    private val emptyCardReturns701: Boolean = false,
    private val requirePlayForBrowse: Boolean = false,
    private val cardState: String = "set",
    private val reportedCount: (() -> Int)? = null,
    private val unavailableBrowses: Int = 0,
    private val log: (String) -> Unit = {},
) {
    enum class Kind { JPG, RAW_JPG, RAW, MP4 }

    data class Photo(val index: Int, val number: Int, val kind: Kind, val timeMs: Long) {
        val id get() = "%08d".format(10000000 + number)
        val name get() = "P%07d".format(1000000 + number)
    }

    private val photos = CopyOnWriteArrayList<Photo>()
    private val blobs = ConcurrentHashMap<String, ByteArray>()
    private var server: ServerSocket? = null
    private var pool: ExecutorService? = null
    @Volatile var port: Int = 0; private set

    // Camera state
    @Volatile var camMode = "play"; private set
    @Volatile var recording = false; private set
    @Volatile var accessGranted = false; private set
    @Volatile private var accessCount = 0
    @Volatile var afX = -1; private set
    @Volatile var afY = -1; private set
    val settings = ConcurrentHashMap<String, String>()
    @Volatile private var flashUntil = 0L
    private val browseCalls = java.util.concurrent.atomic.AtomicInteger()
    val commandLog = CopyOnWriteArrayList<String>()

    // Zoom: position 0..1 integrated over time while a rocker is held.
    @Volatile private var zoomBase = 0f
    @Volatile private var zoomRate = 0f
    @Volatile private var zoomSince = 0L

    // Live view
    @Volatile private var streamTarget: InetSocketAddress? = null
    @Volatile private var streamThread: Thread? = null
    @Volatile var framesSent = 0L; private set

    init {
        val now = System.currentTimeMillis()
        val rnd = Random(7)
        for (i in 0 until initialPhotos) {
            val kind = when {
                i % 7 == 3 -> Kind.MP4
                i % 5 == 1 -> Kind.RAW_JPG
                i % 11 == 6 -> Kind.RAW
                else -> Kind.JPG
            }
            photos += Photo(i, 100 + i, kind, now - (initialPhotos - i) * 3_600_000L - rnd.nextLong(0, 600_000))
        }
    }

    val photoCount: Int get() = photos.size

    fun zoomPosition(): Float {
        val dt = (System.currentTimeMillis() - zoomSince) / 1000f
        return (zoomBase + zoomRate * dt).coerceIn(0f, 1f)
    }

    fun focalMm(): Int = (24.0 * 15.0.pow(zoomPosition().toDouble())).toInt()

    fun start(bind: InetAddress = InetAddress.getLoopbackAddress(), requestedPort: Int = 0): Int {
        val s = ServerSocket()
        s.reuseAddress = true
        s.bind(InetSocketAddress(bind, requestedPort))
        server = s
        port = s.localPort
        val p = Executors.newCachedThreadPool { r -> Thread(r, "mock-tx3").apply { isDaemon = true } }
        pool = p
        p.execute {
            while (!s.isClosed) {
                val c = try { s.accept() } catch (_: Exception) { break }
                p.execute { handle(c) }
            }
        }
        log("Mock TX3 listening on ${bind.hostAddress}:$port")
        return port
    }

    fun stop() {
        stopStream()
        server?.close()
        server = null
        pool?.shutdownNow()
        pool = null
    }

    // ---- HTTP ---------------------------------------------------------------------------

    private class Request(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>, val body: ByteArray)

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
        }
    }

    private fun parse(input: InputStream): Request? {
        val line = readLine(input) ?: return null
        val parts = line.split(' ')
        if (parts.size < 2) return null
        val headers = HashMap<String, String>()
        while (true) {
            val h = readLine(input) ?: break
            if (h.isEmpty()) break
            val idx = h.indexOf(':')
            if (idx > 0) headers[h.substring(0, idx).trim().lowercase()] = h.substring(idx + 1).trim()
        }
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        val body = ByteArray(len)
        var read = 0
        while (read < len) {
            val n = input.read(body, read, len - read)
            if (n < 0) break
            read += n
        }
        val target = parts[1]
        val path = target.substringBefore('?')
        val query = LinkedHashMap<String, String>()
        if (target.contains('?')) {
            target.substringAfter('?').split('&').forEach {
                val k = it.substringBefore('=')
                val v = it.substringAfter('=', "")
                query[URLDecoder.decode(k, "UTF-8")] = URLDecoder.decode(v, "UTF-8")
            }
        }
        return Request(parts[0], path, query, headers, body)
    }

    private fun handle(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = 10_000
                val input = BufferedInputStream(s.getInputStream())
                val req = parse(input) ?: return
                val out = s.getOutputStream()
                when {
                    req.path == "/cam.cgi" -> respondText(out, 200, camCgi(req, s.inetAddress), "text/xml")
                    req.path == "/Lumix/Server0/ddd" -> respondText(out, 200, dddXml(), "text/xml; charset=\"utf-8\"")
                    req.path == "/Server0/CDS_control" && req.method == "POST" -> {
                        commandLog += "browse"
                        if ((requirePlayForBrowse && "camcmd//playmode" !in commandLog) ||
                            browseCalls.incrementAndGet() <= unavailableBrowses ||
                            (photos.isEmpty() && emptyCardReturns701)) {
                            respondText(out, 500, upnpFault701(), "text/xml; charset=\"utf-8\"")
                        } else {
                            respondText(out, 200, browse(String(req.body)), "text/xml; charset=\"utf-8\"")
                        }
                    }
                    req.path.startsWith("/media/") -> media(out, req)
                    else -> respondText(out, 404, "not found", "text/plain")
                }
                out.flush()
            } catch (_: Exception) {
            }
        }
    }

    private fun dddXml(): String = """<?xml version="1.0" encoding="utf-8"?>
<root xmlns="urn:schemas-upnp-org:device-1-0" xmlns:pana="urn:schemas-panasonic-com:pana">
  <device>
    <friendlyName>TX3-9894E1</friendlyName>
    <modelNumber>DC-TX3</modelNumber>
    <pana:X_FirmVersion>1.00</pana:X_FirmVersion>
  </device>
</root>"""

    private fun upnpFault701(): String = """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
<s:Body><s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring>
<detail><UPnPError xmlns="urn:schemas-upnp-org:control-1-0">
<errorCode>701</errorCode><errorDescription>No such object</errorDescription>
</UPnPError></detail></s:Fault></s:Body></s:Envelope>"""

    private fun respondText(out: OutputStream, code: Int, text: String, type: String) {
        val body = text.toByteArray(Charsets.UTF_8)
        writeHead(out, code, mapOf("Content-Type" to type, "Content-Length" to body.size.toString()))
        out.write(body)
    }

    private fun writeHead(out: OutputStream, code: Int, headers: Map<String, String>) {
        val reason = when (code) {
            200 -> "OK"
            206 -> "Partial Content"
            404 -> "Not Found"
            416 -> "Range Not Satisfiable"
            500 -> "Internal Server Error"
            else -> "Error"
        }
        val sb = StringBuilder("HTTP/1.1 $code $reason\r\n")
        headers.forEach { (k, v) -> sb.append(k).append(": ").append(v).append("\r\n") }
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
    }

    private fun ok(extra: String = "") = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<camrply><result>ok</result>$extra</camrply>"
    private fun err(code: String) = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<camrply><result>$code</result></camrply>"

    private fun stateXml(): String {
        val remain = (512 - photos.size).coerceAtLeast(0)
        return "<state><batt>3/3</batt><cammode>$camMode</cammode><remaincapacity>$remain</remaincapacity>" +
            "<sdcardstatus>write_enable</sdcardstatus><sd_memory>$cardState</sd_memory><rec>${if (recording) "on" else "off"}</rec>" +
            "<focal>${focalMm()}</focal><version>DC-TX3 mock 1.0</version></state>"
    }

    private fun startZoom(rate: Float) {
        zoomBase = zoomPosition()
        zoomSince = System.currentTimeMillis()
        zoomRate = rate
    }

    private fun camCgi(req: Request, remote: InetAddress): String {
        val mode = req.query["mode"].orEmpty()
        val type = req.query["type"].orEmpty()
        val value = req.query["value"].orEmpty()
        commandLog += "$mode/$type/$value"
        return when (mode) {
            "accctrl" -> {
                if (++accessCount > accessPolls) {
                    accessGranted = true
                    "ok,TX3-9894E1,$accessMode,encrypted"
                } else {
                    "ok_under_research_no_msg,TX3-9894E1,$accessMode,encrypted"
                }
            }
            "getstate" -> ok(stateXml())
            "get_content_info" -> ok("<total_content_number>${reportedCount?.invoke() ?: photos.size}</total_content_number>")
            "camcmd" -> when (value) {
                "playmode" -> { camMode = "play"; stopStream(); ok() }
                "recmode" -> { camMode = "rec"; ok() }
                "capture" -> { addPhoto(Kind.JPG); flashUntil = System.currentTimeMillis() + 250; ok() }
                "capture_cancel", "autoreviewunlock", "poweroff" -> ok()
                "video_recstart" -> { recording = true; ok() }
                "video_recstop" -> { if (recording) addPhoto(Kind.MP4); recording = false; ok() }
                "tele-normal" -> { startZoom(0.25f); ok() }
                "tele-fast" -> { startZoom(0.8f); ok() }
                "wide-normal" -> { startZoom(-0.25f); ok() }
                "wide-fast" -> { startZoom(-0.8f); ok() }
                "zoomstop" -> { startZoom(0f); ok() }
                "touchafrelease" -> { afX = -1; afY = -1; ok() }
                else -> err("err_param")
            }
            "camctrl" -> if (type == "touchaf") {
                val xy = value.split('/')
                afX = xy.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 1000) ?: 500
                afY = xy.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 1000) ?: 500
                ok()
            } else err("err_param")
            "setsetting" -> { settings[type] = value; ok() }
            "getsetting" -> ok("<settingvalue $type=\"${settings[type] ?: "auto"}\"></settingvalue>")
            "getinfo" -> when (type) {
                "capability" -> ok("<info><model>DC-TX3</model><zoom>15x</zoom><raw>yes</raw><liveview>udp</liveview></info>")
                "curmenu" -> ok("<menuinfo><mainmenu><item id=\"menu_item_id_iso\" enable=\"yes\" value=\"${settings["iso"] ?: "auto"}\"/></mainmenu></menuinfo>")
                "lens" -> ok("<lensinfo><focal_min>24</focal_min><focal_max>360</focal_max><focal>${focalMm()}</focal></lensinfo>")
                else -> ok()
            }
            "startstream" -> {
                val p = value.toIntOrNull() ?: return err("err_param")
                startStream(InetSocketAddress(remote, p))
                ok()
            }
            "stopstream" -> { stopStream(); ok() }
            else -> err("err_non_support")
        }
    }

    // ---- Gallery ------------------------------------------------------------------------

    fun addPhoto(kind: Kind): Photo {
        val n = (photos.maxOfOrNull { it.number } ?: 99) + 1
        val p = Photo(photos.size, n, kind, System.currentTimeMillis())
        photos += p
        log("Mock TX3: new ${kind.name} ${p.name}")
        return p
    }

    private val dateFmt get() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getDefault() }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun mediaUrl(p: Photo, variant: String) = "http://127.0.0.1:$port/media/${p.id}/$variant"

    private fun didlItem(p: Photo): String {
        val sb = StringBuilder()
        val isVideo = p.kind == Kind.MP4
        sb.append("<item id=\"${p.id}\" parentID=\"0\" restricted=\"1\">")
        sb.append("<dc:title>${p.name}.${if (isVideo) "MP4" else if (p.kind == Kind.RAW) "RW2" else "JPG"}</dc:title>")
        sb.append("<dc:date>${dateFmt.format(Date(p.timeMs))}</dc:date>")
        sb.append("<upnp:class>object.item.${if (isVideo) "videoItem" else "imageItem.photo"}</upnp:class>")
        sb.append("<res protocolInfo=\"http-get:*:image/jpeg:DLNA.ORG_PN=JPEG_TN;DLNA.ORG_OP=01;PANASONIC.COM_PN=CAM_TN\" size=\"${size(p, "TN.JPG")}\">${mediaUrl(p, "TN.JPG")}</res>")
        sb.append("<res protocolInfo=\"http-get:*:image/jpeg:DLNA.ORG_PN=JPEG_MED;DLNA.ORG_CI=1;PANASONIC.COM_PN=CAM_LRGTN\" size=\"${size(p, "LRGTN.JPG")}\">${mediaUrl(p, "LRGTN.JPG")}</res>")
        when (p.kind) {
            Kind.JPG -> sb.append(orgRes(p, "image/jpeg", "ORG.JPG"))
            Kind.RAW_JPG -> { sb.append(orgRes(p, "image/jpeg", "ORG.JPG")); sb.append(rawRes(p)) }
            Kind.RAW -> sb.append(rawRes(p))
            Kind.MP4 -> sb.append("<res protocolInfo=\"http-get:*:video/mp4:DLNA.ORG_PN=CAM_AVC_MP4_ORG\" size=\"${size(p, "ORG.MP4")}\">${mediaUrl(p, "ORG.MP4")}</res>")
        }
        sb.append("</item>")
        return sb.toString()
    }

    private fun orgRes(p: Photo, mime: String, v: String) =
        "<res protocolInfo=\"http-get:*:$mime:DLNA.ORG_PN=CAM_ORG\" size=\"${size(p, v)}\">${mediaUrl(p, v)}</res>"

    private fun rawRes(p: Photo) =
        "<res protocolInfo=\"http-get:*:image/x-panasonic-rw2:PANASONIC.COM_PN=CAM_RAW\" size=\"${size(p, "RAW.RW2")}\">${mediaUrl(p, "RAW.RW2")}</res>"

    private fun size(p: Photo, variant: String): Long = blobs["${p.id}/$variant"]?.size?.toLong() ?: when (variant) {
        "RAW.RW2" -> RAW_SIZE.toLong()
        "ORG.MP4" -> MP4_SIZE.toLong()
        else -> 0L
    }

    private fun browse(soap: String): String {
        fun tag(n: String) = Regex("<$n>(.*?)</$n>", RegexOption.DOT_MATCHES_ALL).find(soap)?.groupValues?.get(1)?.trim()
        val start = tag("StartingIndex")?.toIntOrNull() ?: 0
        val count = (tag("RequestedCount")?.toIntOrNull() ?: 50).let { if (it <= 0) 50 else it }
        val snapshot = photos.toList()
        val slice = snapshot.drop(start).take(count)
        val didl = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
            "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" xmlns:pana=\"urn:schemas-panasonic-com:pana\">" +
            slice.joinToString("") { didlItem(it) } + "</DIDL-Lite>"
        return """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body>
<u:BrowseResponse xmlns:u="urn:schemas-upnp-org:service:ContentDirectory:1"><Result>${esc(didl)}</Result>
<NumberReturned>${slice.size}</NumberReturned><TotalMatches>${snapshot.size}</TotalMatches><UpdateID>${snapshot.size}</UpdateID>
</u:BrowseResponse></s:Body></s:Envelope>"""
    }

    private fun blob(p: Photo, variant: String): ByteArray = blobs.getOrPut("${p.id}/$variant") {
        val label = p.name
        when (variant) {
            "TN.JPG" -> renderer.photo(p.number, 160, 120, label)
            "LRGTN.JPG" -> renderer.photo(p.number, 1440, 1080, label)
            "ORG.JPG" -> renderer.photo(p.number, 2400, 1800, label)
            "RAW.RW2" -> deterministic(p.number, RAW_SIZE, "IIU\u0000RW2")
            "ORG.MP4" -> deterministic(p.number, MP4_SIZE, "\u0000\u0000\u0000\u0018ftypmp42")
            else -> ByteArray(0)
        }
    }

    private fun deterministic(seed: Int, size: Int, magic: String): ByteArray {
        val r = Random(seed)
        val b = r.nextBytes(size)
        magic.toByteArray(Charsets.ISO_8859_1).copyInto(b)
        return b
    }

    private fun media(out: OutputStream, req: Request) {
        val parts = req.path.removePrefix("/media/").split('/')
        val photo = photos.firstOrNull { it.id == parts.getOrNull(0) }
        val variant = parts.getOrNull(1)
        if (photo == null || variant == null) { respondText(out, 404, "no media", "text/plain"); return }
        val data = blob(photo, variant)
        val etag = "\"mock-${photo.id}-${variant}-${data.size}\""
        val mime = when {
            variant.endsWith(".MP4") -> "video/mp4"
            variant.endsWith(".RW2") -> "image/x-panasonic-rw2"
            else -> "image/jpeg"
        }
        val range = req.headers["range"]
        val ifRange = req.headers["if-range"]
        var from = 0
        var to = data.size - 1
        var partial = false
        if (range != null && range.startsWith("bytes=") && (ifRange == null || ifRange == etag)) {
            val spec = range.removePrefix("bytes=").substringBefore(',')
            val a = spec.substringBefore('-').toIntOrNull()
            val b = spec.substringAfter('-', "").toIntOrNull()
            if (a != null) { from = a; if (b != null) to = minOf(b, data.size - 1) }
            if (from >= data.size || from > to) {
                writeHead(out, 416, mapOf("Content-Range" to "bytes */${data.size}", "Content-Length" to "0"))
                return
            }
            partial = true
        }
        val len = to - from + 1
        val headers = linkedMapOf("Content-Type" to mime, "Content-Length" to len.toString(), "ETag" to etag, "Accept-Ranges" to "bytes")
        if (partial) headers["Content-Range"] = "bytes $from-$to/${data.size}"
        writeHead(out, if (partial) 206 else 200, headers)
        if (req.method != "HEAD") out.write(data, from, len)
    }

    // ---- Live view ----------------------------------------------------------------------

    @Synchronized
    private fun startStream(target: InetSocketAddress) {
        streamTarget = target
        if (streamThread?.isAlive == true) return
        streamThread = Thread({ streamLoop() }, "mock-tx3-liveview").apply { isDaemon = true; start() }
    }

    @Synchronized
    fun stopStream() {
        streamTarget = null
        streamThread?.interrupt()
        streamThread = null
    }

    val isStreaming: Boolean get() = streamTarget != null

    private fun streamLoop() {
        val sock = try { DatagramSocket() } catch (_: Exception) { return }
        sock.use {
            var frame = 0L
            val period = 1000L / fps.coerceIn(1, 60)
            while (!Thread.currentThread().isInterrupted) {
                val target = streamTarget ?: break
                val state = MockViewState(
                    frame = frame++, zoom = zoomPosition(), focalMm = focalMm(), afX = afX, afY = afY,
                    recording = recording, flash = System.currentTimeMillis() < flashUntil, shots = photos.size,
                )
                try {
                    val jpeg = renderer.liveFrame(state)
                    val packet = packet(jpeg, frame)
                    if (packet.size <= 65_000) {
                        it.send(DatagramPacket(packet, packet.size, target))
                        framesSent++
                    }
                } catch (_: Exception) {
                }
                try { Thread.sleep(period) } catch (_: InterruptedException) { break }
            }
        }
    }

    /** 32-byte base header + extension (length in bytes 30..31) + JPEG, like the camera. */
    private fun packet(jpeg: ByteArray, frame: Long): ByteArray {
        val ext = 12
        val out = ByteArrayOutputStream(32 + ext + jpeg.size)
        val header = ByteArray(32)
        header[0] = 0x01
        header[4] = (frame shr 8).toByte(); header[5] = frame.toByte()
        header[30] = (ext shr 8).toByte(); header[31] = ext.toByte()
        out.write(header)
        out.write(ByteArray(ext) { 0x20 })
        out.write(jpeg)
        return out.toByteArray()
    }

    companion object {
        const val RAW_SIZE = 3 * 1024 * 1024 + 4321
        const val MP4_SIZE = 1536 * 1024 + 77
        const val MOCK_SSID = "TX3-MOCK-0A1B2C"

        fun mockSerial(): String = byteArrayOf(0x0A, 0x1B, 0x2C, 0x3D, 0x4E).toHex()
    }
}
