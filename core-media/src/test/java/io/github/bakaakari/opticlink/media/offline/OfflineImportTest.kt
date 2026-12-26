package io.github.bakaakari.opticlink.media.offline

import io.github.bakaakari.opticlink.api.CameraBrand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfflineImportTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun e(key: String, name: String = "$key.JPG", size: Long = 1000L) =
        RemoteEntry(key, name, takenMs = key.hashCode().toLong(), sizeBytes = size, isVideo = false, isRaw = false)

    // ---- Body identity -------------------------------------------------------------------------

    @Test fun lumixSafeWhenCameraNamesAgree() {
        assertEquals(
            BodyResolution.Safe("lumix:TX3-9894E1", "TX3-9894E1"),
            BodyIdentity.lumix("TX3-9894E1", "tx3-9894e1", "\"TX3-9894E1\""),
        )
    }

    @Test fun lumixUnsafeOnConflictGenericOrMissing() {
        assertEquals(BodyResolution.Unsafe(UnsafeReason.CONFLICT), BodyIdentity.lumix("TX3-9894E1", "TX3-112233", null))
        assertEquals(BodyResolution.Unsafe(UnsafeReason.CONFLICT), BodyIdentity.lumix("TX3-9894E1", null, "TX3-AABBCC"))
        assertEquals(BodyResolution.Unsafe(UnsafeReason.GENERIC_NAME), BodyIdentity.lumix("DC-TX3", null, null))
        assertEquals(BodyResolution.Unsafe(UnsafeReason.NO_IDENTITY), BodyIdentity.lumix(null, " ", null))
    }

    @Test fun lumixModelSsidDoesNotBlockIdentity() {
        // The "already on camera Wi-Fi" path may report a model name as SSID; that is not a conflict.
        assertTrue(BodyIdentity.lumix("TX3-9894E1", null, "DC-TX3") is BodyResolution.Safe)
    }

    @Test fun genericFriendlyNameDoesNotHideGrantIdentity() {
        assertEquals(BodyResolution.Safe("lumix:TX3-9894E1", "TX3-9894E1"),
            BodyIdentity.lumix("DC-TX3", "TX3-9894E1", "TX3-9894E1"))
    }

    @Test fun lumixProfileKeyDerivation() {
        assertEquals("lumix:TX3-9894E1", BodyIdentity.lumixKeyForProfile("TX3-9894E1", "LUMIX"))
        assertEquals("lumix:S5M2X-123456", BodyIdentity.lumixKeyForProfile(null, "S5M2X-123456"))
        assertNull(BodyIdentity.lumixKeyForProfile(null, "LUMIX DC-TX3"))
    }

    @Test fun fujiIdentityAndKeyOwnership() {
        assertEquals(BodyResolution.Safe("fuji:AA:BB:CC:DD:EE:FF", "X-E5"), BodyIdentity.fuji("aa:bb:cc:dd:ee:ff", "X-E5"))
        assertEquals(BodyResolution.Unsafe(UnsafeReason.NO_IDENTITY), BodyIdentity.fuji("", "X-E5"))
        assertTrue(BodyIdentity.fujiKeyBelongs("AA:BB:CC:DD:EE:FF|20261201T100000|DSCF0001.JPG", "aa:bb:cc:dd:ee:ff"))
        assertFalse(BodyIdentity.fujiKeyBelongs("11:22:33:44:55:66|20261201T100000|DSCF0001.JPG", "AA:BB:CC:DD:EE:FF"))
        assertFalse(BodyIdentity.fujiKeyBelongs("|20261201T100000|DSCF0001.JPG", ""))
    }

    @Test fun bodyAlbumIsPerBodyBelowLegacyAlbum() {
        assertEquals("DCIM/LumixLink/TX3-9894E1/", BodyAlbum.lumixRelativeDir("TX3-9894E1"))
        assertEquals("DCIM/LumixLink/a_b/", BodyAlbum.lumixRelativeDir("a/b"))
        assertEquals(BodyAlbum.normalizeDir("DCIM/LumixLink/TX3/"), BodyAlbum.normalizeDir("/dcim/lumixlink/tx3"))
    }

    // ---- Baseline & incremental -----------------------------------------------------------------

    @Test fun firstCompleteListingIsBaselineNotDownloaded() {
        val s = ImportPlanner.absorbListing(BodyImportState("b"), listOf(e("1"), e("2")), ListingEnd.END, autoImport = true, nowMs = 10)
        assertEquals(10L, s.baselineAtMs)
        assertTrue(s.queued.isEmpty())
        assertEquals(setOf("1", "2"), s.knownKeys)
    }

    @Test fun partialFirstListingNeverSetsBaselineOrAutoQueues() {
        val s = ImportPlanner.absorbListing(BodyImportState("b"), listOf(e("1")), ListingEnd.INTERRUPTED, autoImport = true, nowMs = 10)
        assertNull(s.baselineAtMs)
        assertTrue(s.queued.isEmpty())
        // A later complete listing sets the baseline still without auto-queuing anything.
        val s2 = ImportPlanner.absorbListing(s, listOf(e("3"), e("1")), ListingEnd.END, autoImport = true, nowMs = 20)
        assertEquals(20L, s2.baselineAtMs)
        assertTrue(s2.queued.isEmpty())
    }

    @Test fun newShotsAfterBaselineAreAutoQueuedNewestFirst() {
        val base = BodyImportState("b", knownKeys = setOf("1", "2"), baselineAtMs = 1)
        val s = ImportPlanner.absorbListing(base, listOf(e("4"), e("3"), e("2"), e("1")), ListingEnd.END, autoImport = true, nowMs = 5)
        assertEquals(listOf("4", "3"), s.queued)
        assertEquals(setOf("4", "3"), s.autoQueued)
        // Re-absorbing the same listing does not duplicate.
        val again = ImportPlanner.absorbListing(s, listOf(e("4"), e("3")), ListingEnd.INTERRUPTED, autoImport = true, nowMs = 6)
        assertEquals(listOf("4", "3"), again.queued)
    }

    @Test fun autoImportOffOnlyLearnsKeys() {
        val base = BodyImportState("b", knownKeys = setOf("1"), baselineAtMs = 1)
        val s = ImportPlanner.absorbListing(base, listOf(e("2"), e("1")), ListingEnd.END, autoImport = false, nowMs = 5)
        assertTrue(s.queued.isEmpty())
        assertEquals(setOf("1", "2"), s.knownKeys)
    }

    @Test fun sameCountReplacementRetiresOnlyTheMissingPhotoOnBothBrands() {
        val old = listOf(e("a"), e("b"))
        val fresh = listOf(e("a"), e("c"))
        for (brand in listOf(CameraBrand.FUJIFILM, CameraBrand.LUMIX)) {
            val snap = BodySnapshot("b", brand, "test", old, 1L, true)
            val st = BodyImportState("b", queued = listOf("a", "b"), knownKeys = setOf("a","b"),
                failures = mapOf("b" to 2), baselineAtMs = 1L)
            val interrupted = ImportPlanner.mergeListing(snap, "b", brand, "test", fresh.take(1), ListingEnd.INTERRUPTED, 9L)
            assertEquals(1L, interrupted.listedAtMs)
            assertEquals(old, interrupted.entries)
            val updated = ImportPlanner.mergeListing(snap, "b", brand, "test", fresh, ListingEnd.END, 10L)
            assertEquals(fresh, updated.entries)
            val done = ImportPlanner.absorbListing(st, fresh, ListingEnd.END, false, 10L)
            assertEquals(listOf("a"), done.queued)
            assertTrue(done.failures.isEmpty())
            assertEquals(setOf("a", "c"), done.knownKeys)
        }
    }

    @Test fun completeListingDropsAbsentExplicitPicks() {
        val base = BodyImportState("b", queued = listOf("gone", "1"), knownKeys = setOf("1", "gone"), baselineAtMs = 1)
        val s = ImportPlanner.absorbListing(base, listOf(e("1")), ListingEnd.END, autoImport = true, nowMs = 5)
        assertEquals(listOf("1"), s.queued)
        // An interrupted listing is not proof of deletion.
        val keep = ImportPlanner.absorbListing(base, listOf(e("1")), ListingEnd.INTERRUPTED, autoImport = true, nowMs = 5)
        assertEquals(listOf("gone", "1"), keep.queued)
    }

    @Test fun mergeKeepsOlderTailUnlessListingReachedEnd() {
        val old = BodySnapshot("b", CameraBrand.LUMIX, "TX3", listOf(e("2"), e("1")), 1, complete = true)
        val tail = ImportPlanner.mergeListing(old, "b", CameraBrand.LUMIX, "TX3", listOf(e("3"), e("2")), ListingEnd.INTERRUPTED, 9)
        assertEquals(old.entries, tail.entries)
        assertFalse(tail.complete)
        val full = ImportPlanner.mergeListing(old, "b", CameraBrand.LUMIX, "TX3", listOf(e("3")), ListingEnd.END, 9)
        assertEquals(listOf("3"), full.entries.map { it.key })
        val first = ImportPlanner.mergeListing(null, "b", CameraBrand.LUMIX, "TX3", listOf(e("3")), ListingEnd.INTERRUPTED, 9)
        assertFalse(first.complete)
    }

    // ---- Plan / local comparison / failures --------------------------------------------------------

    @Test fun planRechecksPreviouslyImportedFiles() {
        val st = BodyImportState(
            "b",
            queued = listOf("a", "b", "c", "d", "gone"),
            imported = setOf("b"),
            failures = mapOf("d" to ImportPlanner.MAX_FAILURES),
        )
        val camera = listOf(e("a"), e("b"), e("c", size = 500), e("d"))
        val local = listOf(LocalFile("c.JPG", 500, inBodyAlbum = true))
        val plan = ImportPlanner.plan(st, camera, local)
        assertEquals(listOf("a", "b"), plan.download.map { it.key })
        assertEquals(listOf("c"), plan.alreadyLocal)
        assertEquals(listOf("gone"), plan.missing)
        assertEquals(listOf("d"), plan.parked)
    }

    @Test fun localMatchRules() {
        val entry = e("p", name = "P1010001.JPG", size = 6_000_000)
        // Same body folder: a different known size is a reused file number, not the same picture.
        assertFalse(ImportPlanner.isLocal(entry, listOf(LocalFile("P1010001.JPG", 5_000_000, true))))
        assertFalse(ImportPlanner.isLocal(entry, listOf(LocalFile("p1010001.jpg", 0, true))))
        // Legacy shared album needs a known equal size.
        assertTrue(ImportPlanner.isLocal(entry, listOf(LocalFile("P1010001.JPG", 6_000_000, false))))
        assertFalse(ImportPlanner.isLocal(entry.copy(sizeBytes = -1), listOf(LocalFile("P1010001.JPG", 6_000_000, false))))
    }

    @Test fun failuresCountOnlyWhenLinkStayedUpAndUserRequeueClearsPark() {
        var st = BodyImportState("b", queued = listOf("a"))
        st = ImportPlanner.markFailed(st, "a", linkLost = true)
        assertTrue(st.failures.isEmpty())
        repeat(ImportPlanner.MAX_FAILURES) { st = ImportPlanner.markFailed(st, "a", linkLost = false) }
        assertEquals(listOf("a"), ImportPlanner.plan(st, listOf(e("a")), emptyList()).parked)
        st = ImportPlanner.enqueue(st, listOf("a"))
        assertEquals(listOf("a"), ImportPlanner.plan(st, listOf(e("a")), emptyList()).download.map { it.key })
    }

    @Test fun markImportedAndDequeue() {
        var st = BodyImportState("b", queued = listOf("a", "b", "c"), autoQueued = setOf("a"))
        st = ImportPlanner.markImported(st, listOf("a"))
        assertEquals(listOf("b", "c"), st.queued)
        assertTrue("a" in st.imported && "a" in st.knownKeys && st.autoQueued.isEmpty())
        st = ImportPlanner.dequeue(st, listOf("c"))
        assertEquals(listOf("b"), st.queued)
        // Re-queuing an imported key forgets the import so the plan re-checks the phone.
        st = ImportPlanner.enqueue(st, listOf("a"))
        assertEquals(listOf("b", "a"), st.queued)
        assertFalse("a" in st.imported)
        assertTrue(ImportPlanner.clearQueue(st).queued.isEmpty())
    }

    // ---- Persistence -------------------------------------------------------------------------------

    @Test fun storeRoundTripsAwkwardValuesAndIsolatesBodies() {
        val store = OfflineStore(tmp.root)
        val key = "fuji:AA:BB:CC:DD:EE:FF"
        val entry = RemoteEntry(
            key = "AA:BB:CC:DD:EE:FF|2026\t12|a;b=c%.JPG",
            name = "DSCF0001.JPG",
            takenMs = 123,
            sizeBytes = 456,
            isVideo = true,
            isRaw = true,
            extra = mapOf("orig" to "http://h/DO1.JPG?a=b;c", "x%" to "\n"),
        )
        val record = OfflineStore.Record(
            BodySnapshot(key, CameraBrand.FUJIFILM, "X-E5 \"mine\"", listOf(entry), 99, complete = true),
            BodyImportState(key, listOf(entry.key, "k2"), setOf("k2"), setOf("i"), setOf("k", entry.key), 77, mapOf("k2" to 2)),
        )
        store.save(record)
        assertEquals(record, store.load(key))
        // Another body never sees it, and a missing file reads as an empty ledger.
        assertEquals(OfflineStore.Record(null, BodyImportState("lumix:TX3-9894E1")), store.load("lumix:TX3-9894E1"))
        store.delete(key)
        assertNull(store.load(key).snapshot)
    }

    @Test fun handPicksSurviveInterruptionAndRestartAndResumeOnlyRemainingSeven() {
        val store = OfflineStore(tmp.root)
        val shots = (1..10).map { e("shot$it") }
        val ordered = shots.map { it.key }
        val queued = ImportPlanner.enqueue(BodyImportState("cam"), ordered)
        val partial = ImportPlanner.markImported(queued, ordered.take(3))
        val swapped = ImportPlanner.absorbListing(partial, listOf(e("other")), ListingEnd.INTERRUPTED, false, 1)
        store.save(OfflineStore.Record(null, swapped))
        val again = store.load("cam").state
        assertEquals(ordered.drop(3), ImportPlanner.plan(again, listOf(e("other")), emptyList()).missing)
        val plan = ImportPlanner.plan(again, shots, emptyList())
        assertEquals(shots.drop(3), plan.download)
        assertTrue(ImportPlanner.plan(ImportPlanner.markImported(again, ordered.drop(3)), shots, emptyList()).download.isEmpty())
    }

    @Test fun emptyCardClearsBothManualAndAutomaticWork() {
        val base = BodyImportState("b", listOf("a","b"), setOf("a","b"), baselineAtMs = 1)
        val promoted = ImportPlanner.enqueue(base, listOf("b"))
        val picked = promoted.copy(imported = setOf("x"), failures = mapOf("a" to 2), queuedSizes = mapOf("b" to 32L))
        assertEquals(picked, ImportPlanner.absorbListing(picked, emptyList(), ListingEnd.INTERRUPTED, true, 2))
        val empty = ImportPlanner.absorbListing(picked, emptyList(), ListingEnd.END, true, 2)
        assertEquals(BodyImportState("b", baselineAtMs = empty.baselineAtMs), empty)
    }

    @Test fun conflictingKeysAndDuplicateNamesNeverProveDownloaded() {
        val st = BodyImportState("b", listOf("1","2"))
        val entries = listOf(e("1","x.JPG"), e("2","x.JPG"))
        val plan = ImportPlanner.plan(st, entries, listOf(LocalFile("x.JPG",1000,true)))
        assertEquals(entries, plan.download)
        assertEquals(listOf("1"), ImportPlanner.plan(st, entries + entries[0], emptyList()).missing)
    }

    @Test fun damagedStoreRefusesOverwrite() {
        val store = OfflineStore(tmp.root)
        store.save(OfflineStore.Record(null, BodyImportState("b", queued = listOf("x"))))
        tmp.root.listFiles()!!.single { it.name.endsWith(".body") }.writeText("garbage")
        val damaged = store.load("b")
        assertTrue(store.damaged("b"))
        assertTrue(runCatching { store.save(damaged) }.isFailure)
    }

    @Test fun truncatedFileRestoresPreviousLedgerAndKeepsCorruptCopy() {
        val store = OfflineStore(tmp.root)
        val first = OfflineStore.Record(null, BodyImportState("a", queued = listOf("1")))
        store.save(first)
        store.save(first.copy(state = first.state.copy(queued = listOf("1","2"))))
        val file = tmp.root.listFiles()!!.single { it.name.endsWith(".body") }
        file.writeText(file.readText().substringBefore("queued"))
        assertEquals(first, store.load("a"))
        assertTrue(store.recovered("a"))
        store.save(first)
        assertTrue(java.io.File(file.path + ".corrupt").exists())
        assertEquals(first, OfflineStore(tmp.root).load("a"))
    }

    @Test fun failedWriteDoesNotLoseLastConfirmedQueue() {
        val store = OfflineStore(tmp.root)
        val first = OfflineStore.Record(null, BodyImportState("a", queued = listOf("1")))
        store.save(first)
        val file = tmp.root.listFiles()!!.single { it.name.endsWith(".body") }
        java.io.File(file.path + ".tmp").mkdir()
        assertTrue(runCatching { store.save(first.copy(state = BodyImportState("a"))) }.isFailure)
        assertEquals(first, OfflineStore(tmp.root).load("a"))
    }

    @Test fun queuedSizeSurvivesReloadAndDoesNotFollowAReusedNumber() {
        val store = OfflineStore(tmp.root)
        val original = listOf(e("a",size=99))
        val other = listOf(e("a",size=100))
        val st = ImportPlanner.pinSizes(BodyImportState("cam", listOf("a")), original)
        store.save(OfflineStore.Record(null, st))
        val changed = ImportPlanner.pinSizes(store.load("cam").state, other)
        assertEquals(listOf("a"), ImportPlanner.plan(changed, other, emptyList()).missing)
        assertTrue(ImportPlanner.absorbListing(changed, other, ListingEnd.END, true, 8).queued.isEmpty())
        assertEquals(original, ImportPlanner.plan(changed, original, emptyList()).download)
        assertTrue(ImportPlanner.dequeue(changed,listOf("a")).queuedSizes.isEmpty())
    }

    @Test fun reinsertingOriginalCardDoesNotQueueTheWholeCard() {
        val original = listOf(e("a"), e("b"))
        val state = ImportPlanner.absorbListing(BodyImportState("b"), original, ListingEnd.END, true, 1)
        val other = ImportPlanner.absorbListing(state, listOf(e("c")), ListingEnd.END, true, 2)
        assertTrue(ImportPlanner.absorbListing(other, original, ListingEnd.END, true, 3).queued.isEmpty())
    }
}
