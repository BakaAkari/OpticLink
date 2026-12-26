package io.github.bakaakari.lumixlink

import io.github.bakaakari.lumixlink.mock.MockTx3Server
import io.github.bakaakari.lumixlink.protocol.AccessResult
import io.github.bakaakari.lumixlink.protocol.LumixBleProtocol
import io.github.bakaakari.lumixlink.protocol.LumixDownloader
import io.github.bakaakari.lumixlink.protocol.LumixLiveViewReceiver
import io.github.bakaakari.lumixlink.protocol.LumixUpnpBrowser
import io.github.bakaakari.lumixlink.protocol.LumixWifiClient
import io.github.bakaakari.lumixlink.protocol.MediaKind
import io.github.bakaakari.lumixlink.protocol.UrlOpener
import kotlinx.coroutines.runBlocking
import io.github.bakaakari.lumixlink.protocol.DirectoryUnavailable
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.nio.file.Files
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class MockTx3IntegrationTest {
    private lateinit var server: MockTx3Server
    private lateinit var client: LumixWifiClient
    private lateinit var upnp: LumixUpnpBrowser
    private lateinit var tmp: File

    @Before fun setUp() {
        server = MockTx3Server(initialPhotos = 60, accessPolls = 2, fps = 30)
        val port = server.start()
        client = LumixWifiClient("127.0.0.1", port)
        upnp = LumixUpnpBrowser("127.0.0.1", port)
        tmp = Files.createTempDirectory("lumixlink").toFile()
    }

    @After fun tearDown() {
        server.stop()
        tmp.deleteRecursively()
    }

    @Test fun reqAccHandshakeAndModes() {
        val udn = LumixBleProtocol.clientUdn(byteArrayOf(1, 2, 3, 4, 5, 6))
        assertEquals(AccessResult.GRANTED, client.requestAccess(udn, "LumixLink", timeoutMs = 5000, pollMs = 20))
        assertTrue(server.accessGranted)
        assertEquals("TX3-9894E1", client.lastGrantedCameraName)
        assertEquals("remote", client.lastGrantedMode)
        assertTrue(server.commandLog.any { it.contains("req_acc/$udn") })
        assertTrue(client.playMode().ok)
        val st = client.keepAlive()!!
        assertEquals("play", st.camMode)
        assertEquals("3/3", st.battery)
        assertEquals("set", st.sdMemory)
        assertFalse(st.recording)
        // Verify keepAlive uses plain mode=getstate (no wasted type=keep_alive round-trip)
        assertTrue(server.commandLog.any { it == "getstate//" })
        assertFalse(server.commandLog.any { it.contains("keep_alive") })
        assertTrue(client.enableRawSend().ok)
        assertTrue(client.capability().body.contains("DC-TX3"))
        val ddd = upnp.fetchDeviceDescription()
        assertNotNull(ddd)
        assertEquals("DC-TX3", ddd!!.modelNumber)
        assertEquals("TX3-9894E1", ddd.friendlyName)
        assertEquals("1.00", ddd.firmVersion)
    }

    @Test fun uploadModeRejectedImmediatelyAsWrongMode() {
        val uploadServer = MockTx3Server(initialPhotos = 0, accessPolls = 1, accessMode = "upload")
        val p = uploadServer.start()
        try {
            val uploadClient = LumixWifiClient("127.0.0.1", p)
            val udn = LumixBleProtocol.clientUdn(byteArrayOf(1, 2, 3, 4, 5, 6))
            assertEquals(AccessResult.WRONG_MODE, uploadClient.requestAccess(udn, "LumixLink", timeoutMs = 3000, pollMs = 20))
            assertEquals("upload", uploadClient.lastGrantedMode)
        } finally {
            uploadServer.stop()
        }
    }

    private fun withGallery(camera: MockTx3Server, check: suspend (CameraSession) -> Unit) {
        val port = camera.start()
        try {
            val session = CameraSession("127.0.0.1", port, port, null) {}
            session.seedMode("play")
            runBlocking { check(session) }
        } finally {
            camera.stop()
        }
    }

    @Test fun seededPlayStillEntersPlaybackAndRecoversFromTransient701() {
        val camera = MockTx3Server(initialPhotos = 137, requirePlayForBrowse = true, unavailableBrowses = 1)
        withGallery(camera) { session ->
            val (total, page) = session.firstMediaPage(50)
            assertEquals(137, total)
            assertEquals(50, page.size)
            assertTrue(page.first().id > page.last().id)
            assertEquals(listOf("camcmd//playmode", "get_content_info//", "browse"), camera.commandLog.take(3))
            assertEquals(2, camera.commandLog.count { it == "browse" })
        }
    }

    @Test fun persistent701WithMediaIsNotAnEmptyCard() {
        val camera = MockTx3Server(initialPhotos = 4, unavailableBrowses = 5)
        withGallery(camera) { session ->
            val failure = runCatching { session.firstMediaPage(50) }.exceptionOrNull()
            assertTrue(failure is DirectoryUnavailable)
            assertEquals(3, camera.commandLog.count { it == "browse" })
        }
    }

    @Test fun emptyCardNeedsIndependentCountConfirmation() {
        withGallery(MockTx3Server(initialPhotos = 0, emptyCardReturns701 = true)) { session ->
            assertTrue(runCatching { session.upnp.totalCount() }.exceptionOrNull() is DirectoryUnavailable)
            val (total, page) = session.firstMediaPage(50)
            assertEquals(0, total)
            assertTrue(page.isEmpty())
        }
    }

    @Test fun lastZeroCannotEraseAnEarlierPositiveCount() {
        val counts = java.util.concurrent.atomic.AtomicInteger(2)
        withGallery(MockTx3Server(initialPhotos = 0, emptyCardReturns701 = true, reportedCount = { counts.getAndDecrement() })) { session ->
            assertTrue(runCatching { session.firstMediaPage(50) }.exceptionOrNull() is DirectoryUnavailable)
        }
    }

    @Test fun noCardIsNotAnEmptyCard() {
        withGallery(MockTx3Server(initialPhotos = 0, emptyCardReturns701 = true, cardState = "unset")) { session ->
            assertTrue(runCatching { session.firstMediaPage(50) }.exceptionOrNull() is java.io.IOException)
        }
    }

    @Test fun firstPageMustMatchCgiTotal() {
        withGallery(MockTx3Server(initialPhotos = 4, reportedCount = { 3 })) { session ->
            assertTrue(runCatching { session.firstMediaPage(50) }.exceptionOrNull() is java.io.IOException)
        }
    }

    @Test fun tailFirstBrowseNewestFirst() {
        val total = upnp.totalCount()
        assertEquals(60, total)
        val page0 = upnp.newestPage(total, 0)
        assertEquals(50, page0.size)
        val page1 = upnp.newestPage(total, 1)
        assertEquals(10, page1.size)
        assertTrue(upnp.newestPage(total, 2).isEmpty())
        val ids = (page0 + page1).map { it.id.toInt() }
        assertEquals(ids.sortedDescending(), ids)
        assertEquals(60, ids.toSet().size)
        assertTrue(page0.any { it.kind == MediaKind.VIDEO })
        assertTrue(page0.any { it.kind == MediaKind.RAW_JPG })
        assertTrue(page0.all { it.thumbUrl != null && it.largeUrl != null })
    }

    @Test fun rangeResumeDownload() {
        val total = upnp.totalCount()
        val raw = upnp.newestPage(total, 0).first { it.hasRaw }
        val dest = File(tmp, "raw.RW2")
        val dl = LumixDownloader()
        var reads = 0
        try {
            dl.download(raw.rawUrl!!, dest, isCancelled = { ++reads > 4 })
        } catch (_: CancellationException) {
        }
        val part = dl.partFile(dest)
        assertTrue(part.exists())
        val partial = part.length()
        assertTrue(partial in 1..MockTx3Server.RAW_SIZE.toLong() - 1)
        assertTrue(dl.validatorFile(dest).readText().startsWith("\"mock-"))

        val codes = mutableListOf<Int>()
        val spy = UrlOpener { url ->
            object : HttpURLConnection(url) {
                val inner = url.openConnection() as HttpURLConnection
                override fun connect() = inner.connect()
                override fun disconnect() = inner.disconnect()
                override fun usingProxy() = false
                override fun setRequestProperty(key: String, value: String) = inner.setRequestProperty(key, value)
                override fun getResponseCode() = inner.responseCode.also { codes += it }
                override fun getHeaderField(name: String): String? = inner.getHeaderField(name)
                override fun getContentLengthLong() = inner.contentLengthLong
                override fun getInputStream() = inner.inputStream
                override fun setConnectTimeout(timeout: Int) { inner.connectTimeout = timeout }
                override fun setReadTimeout(timeout: Int) { inner.readTimeout = timeout }
                override fun setUseCaches(usecaches: Boolean) { inner.useCaches = usecaches }
            }
        }
        var last = 0L
        val file = LumixDownloader(spy).download(raw.rawUrl!!, dest) { last = it.bytes }
        assertEquals(listOf(206), codes)
        assertEquals(MockTx3Server.RAW_SIZE.toLong(), file.length())
        assertEquals(MockTx3Server.RAW_SIZE.toLong(), last)
        assertFalse(part.exists())
        val fresh = LumixDownloader().download(raw.rawUrl!!, File(tmp, "fresh.RW2"))
        assertArrayEquals(fresh.readBytes(), file.readBytes())
        assertTrue(file.readBytes().copyOfRange(0, 3).contentEquals("IIU".toByteArray()))
    }

    @Test fun staleValidatorRestartsFromZero() {
        val item = upnp.newestPage(upnp.totalCount(), 0).first { it.kind == MediaKind.VIDEO }
        val dest = File(tmp, "v.MP4")
        val dl = LumixDownloader()
        dl.partFile(dest).writeBytes(ByteArray(1000) { 7 })
        dl.validatorFile(dest).writeText("\"stale\"")
        val out = dl.download(item.originalUrl!!, dest)
        assertEquals(MockTx3Server.MP4_SIZE.toLong(), out.length())
        assertFalse(out.readBytes().copyOfRange(0, 1000).all { it == 7.toByte() })
    }

    @Test fun liveViewZoomTouchAfCaptureAndStop() {
        assertTrue(client.recMode().ok)
        assertEquals("rec", client.keepAlive()!!.camMode)
        val frames = AtomicReference<String>()
        val firstFrame = CountDownLatch(1)
        val receiver = LumixLiveViewReceiver { jpeg ->
            frames.set(String(jpeg, Charsets.ISO_8859_1))
            firstFrame.countDown()
        }
        val udpPort = receiver.start()
        try {
            assertTrue(client.startStream(udpPort).ok)
            assertTrue("no live view frame", firstFrame.await(5, TimeUnit.SECONDS))
            assertTrue(frames.get().startsWith("ÿØLV"))

            val focal0 = server.focalMm()
            assertEquals(24, focal0)
            assertTrue(client.zoom(LumixWifiClient.Zoom.TELE_FAST).ok)
            Thread.sleep(400)
            assertTrue(client.zoom(LumixWifiClient.Zoom.STOP).ok)
            val focal1 = server.focalMm()
            assertTrue("zoom did not move: $focal1", focal1 > 40)
            Thread.sleep(150)
            assertEquals(focal1, server.focalMm())
            assertEquals(focal1, client.keepAlive()!!.focalMm)

            assertTrue(client.touchAf(250, 750).ok)
            assertEquals(250, server.afX); assertEquals(750, server.afY)
            waitUntil { frames.get().contains("af=250/750") }
            waitUntil { frames.get().contains("focal=$focal1") }

            val before = upnp.totalCount()
            assertTrue(client.capture().ok)
            assertEquals(before + 1, upnp.totalCount())
            val newest = upnp.newestPage(before + 1, 0).first()
            assertEquals(MediaKind.JPG, newest.kind)

            assertTrue(client.videoRecStart().ok)
            assertTrue(client.keepAlive()!!.recording)
            assertTrue(client.videoRecStop().ok)
            assertEquals(before + 2, upnp.totalCount())

            assertTrue(client.stopStream().ok)
            assertFalse(server.isStreaming)
            val sent = server.framesSent
            Thread.sleep(200)
            assertTrue(server.framesSent - sent <= 1)
        } finally {
            receiver.stop()
        }
        assertNotNull(server.commandLog.firstOrNull { it.startsWith("stopstream") })
    }

    @Test fun badRequestsAreHandled() {
        assertEquals("err_non_support", client.cmd("mode=bogus").result)
        assertEquals("err_param", client.cmd("mode=camcmd&value=nope").result)
        try {
            LumixDownloader().download("http://127.0.0.1:${server.port}/media/none/ORG.JPG", File(tmp, "x"))
            throw AssertionError("expected 404")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("404"))
        }
    }

    private fun waitUntil(timeoutMs: Long = 3000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("condition not met")
            Thread.sleep(20)
        }
    }
}
