package io.github.bakaakari.opticlink

import org.junit.Assert.assertEquals
import org.junit.Test

class IdlePolicyTest {
    @Test fun foregroundCountsOnlyUserActivity() {
        val timer = IdlePolicy()
        timer.visible(0, true)
        assertEquals(15000L, timer.remaining(105000, false))
        timer.touch(106000)
        assertEquals(0L, timer.remaining(226000, false))
    }
    @Test fun backgroundProtectsTasksAndAllowsInternalNavigation() {
        val timer = IdlePolicy()
        timer.visible(0, false)
        assertEquals(1L, timer.remaining(14999, false))
        assertEquals(15000L, timer.remaining(900000, true))
        assertEquals(0L, timer.remaining(915000, false))
        timer.visible(916000, true)
        assertEquals(120000L, timer.remaining(916000, false))
    }
}
