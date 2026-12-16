package io.github.bakaakari.opticlink

import io.github.bakaakari.opticlink.offline.migrateFujiQueue
import io.github.bakaakari.opticlink.media.offline.*
import org.junit.Assert.*
import org.junit.Test

class FujiQueueMigrationTest {
    private val key = "camera|date|DSCF0001.JPG"
    private val legacy = BodyImportState("b", listOf(key), baselineAtMs = 1, queuedSizes = mapOf(key to 42L))
    private fun shot(slot: Int) = RemoteEntry("$key|s$slot", "DSCF0001.JPG", 1, 42, false, false)

    @Test fun migrateOnlyUniqueExactMatch() {
        val live = listOf(shot(1))
        val st = migrateFujiQueue(legacy, live)
        assertEquals(listOf(shot(1).key), st.queued)
        assertEquals(42L, st.queuedSizes[shot(1).key])
        assertEquals(st, migrateFujiQueue(st, listOf(shot(2))))
        assertEquals(legacy.queued, migrateFujiQueue(legacy, listOf(shot(1).copy(sizeBytes = 40))).queued)
    }

    @Test fun ambiguousOldPickDoesNotFetchBothAsNew() {
        val live = listOf(shot(1), shot(2))
        val st = ImportPlanner.absorbListing(migrateFujiQueue(legacy, live), live, ListingEnd.END, true, 2)
        assertEquals(legacy.queued, st.queued)
        assertTrue(ImportPlanner.plan(st, live, emptyList()).download.isEmpty())
    }
}
