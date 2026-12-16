package pl.mwgo.ffsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FujiPhotoKeyTest {

    private val mac = "AA:BB:CC:DD:EE:01"
    private val date = "20261215T120000"
    private val legacy = "$mac|$date|DSCF0001.JPG"
    private val s1 = FujiPhotoKey.of(mac, date, "DSCF0001.JPG", 1)
    private val s2 = FujiPhotoKey.of(mac, date, "DSCF0001.JPG", 2)

    @Test
    fun keyCarriesPhysicalCardWhicheverSlotModeReportedIt() {
        assertEquals("$legacy|s1", s1)
        assertEquals(s1, FujiPhotoKey.of(mac, date, "DSCF0001.JPG", 3))
        assertEquals(s2, FujiPhotoKey.of(mac, date, "DSCF0001.JPG", 6))
        assertEquals("$legacy|s0", FujiPhotoKey.of(mac, date, "DSCF0001.JPG", 0))
        assertEquals("$legacy|s3", FujiPhotoKey.of(mac, date, "DSCF0001.JPG", 7))
        assertFalse(s1 == s2)
    }

    @Test
    fun partsAndForms() {
        assertEquals(legacy, FujiPhotoKey.base(s2))
        assertEquals(legacy, FujiPhotoKey.base(legacy))
        assertTrue(FujiPhotoKey.isLegacy(legacy))
        assertFalse(FujiPhotoKey.isLegacy(s1))
        assertFalse(FujiPhotoKey.isLegacy("edit|content://media/1"))
        assertEquals(2, FujiPhotoKey.cardOfKey(s2))
        assertNull(FujiPhotoKey.cardOfKey(legacy))
        assertEquals(date, FujiPhotoKey.captureDate(s1))
        assertEquals(date, FujiPhotoKey.captureDate(legacy))
        assertNull(FujiPhotoKey.captureDate("edit|content://media/1"))
        assertEquals(s2, FujiPhotoKey.withSlot(legacy, 4))
        assertEquals(s1, FujiPhotoKey.withSlot(s1, 2))
        // A blank date (rare) keeps its card apart too.
        assertEquals(0, FujiPhotoKey.cardOfKey(FujiPhotoKey.of(mac, "", "X.JPG", 0)))
    }

    @Test
    fun legacyRecordStandsForTheOnlyListedPictureOfItsDateAndName() {
        val r = FujiPhotoKey.resolve(setOf(legacy), listOf(s1))
        assertEquals(mapOf(s1 to legacy), r.alias)
        assertTrue(r.blocked.isEmpty())
    }

    @Test
    fun legacyRecordSharedByTwoCardsStandsForNoneAndBlocksBoth() {
        val r = FujiPhotoKey.resolve(setOf(legacy), listOf(s1, s2))
        assertTrue(r.alias.isEmpty())
        assertEquals(setOf(s1, s2), r.blocked)
    }

    @Test
    fun exactRecordWinsAndAmbiguousLegacyStillBlocksTheOther() {
        val r = FujiPhotoKey.resolve(setOf(legacy, s1), listOf(s1, s2))
        assertTrue(r.alias.isEmpty())
        assertEquals(setOf(s2), r.blocked)
        // Both exact: nothing to resolve.
        val exact = FujiPhotoKey.resolve(setOf(s1, s2), listOf(s1, s2))
        assertTrue(exact.alias.isEmpty() && exact.blocked.isEmpty())
    }

    @Test
    fun explicitCardNeverFollowsAnotherCard() {
        assertTrue(FujiPhotoKey.resolve(setOf(s1), listOf(s2)).alias.isEmpty())
        assertTrue(FujiPhotoKey.remap(listOf(s1), listOf(s2)).isEmpty())
        // A card-specific record of a third card blocks nothing when two cards list the name.
        val s3 = FujiPhotoKey.of(mac, date, "DSCF0001.JPG", 7)
        val r = FujiPhotoKey.resolve(setOf(s3), listOf(s1, s2))
        assertTrue(r.alias.isEmpty() && r.blocked.isEmpty())
    }

    @Test
    fun otherCamerasAndEditsAreNeverMatched() {
        val other = "AA:BB:CC:DD:EE:02|$date|DSCF0001.JPG"
        val r = FujiPhotoKey.resolve(setOf(other, "edit|content://media/1"), listOf(s1))
        assertTrue(r.alias.isEmpty() && r.blocked.isEmpty())
    }

    @Test
    fun remapForOuterQueueOnlyOnUniqueMatch() {
        val lone = "$mac|20261215T120100|DSCF0002.JPG"
        val loneNow = FujiPhotoKey.of(mac, "20261215T120100", "DSCF0002.JPG", 2)
        val gone = "$mac|20200101T000000|DSCF9999.JPG"
        val map = FujiPhotoKey.remap(listOf(legacy, lone, gone, s1), listOf(s1, s2, loneNow))
        assertEquals(mapOf(lone to loneNow), map)
    }
}
