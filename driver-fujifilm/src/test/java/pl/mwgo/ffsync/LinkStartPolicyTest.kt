package pl.mwgo.ffsync

import org.junit.Assert.assertEquals
import org.junit.Test
import pl.mwgo.ffsync.LinkStartPolicy.AfterLoss
import pl.mwgo.ffsync.LinkStartPolicy.Refresh

class LinkStartPolicyTest {

    @Test
    fun `presence never starts a link`() {
        for (watched in listOf(true, false)) for (on in listOf(true, false)) {
            val action = LinkStartPolicy.refresh(watched, on, linkRunning = false)
            assert(action == Refresh.SHOW || action == Refresh.HIDE) { "$watched/$on -> $action" }
        }
        assertEquals(Refresh.SHOW, LinkStartPolicy.refresh(watched = true, on = true, linkRunning = false))
        assertEquals(Refresh.HIDE, LinkStartPolicy.refresh(watched = true, on = false, linkRunning = false))
        assertEquals(Refresh.HIDE, LinkStartPolicy.refresh(watched = false, on = true, linkRunning = false))
    }

    @Test
    fun `a running link is left alone while watched and ended when not`() {
        assertEquals(Refresh.NONE, LinkStartPolicy.refresh(watched = true, on = true, linkRunning = true))
        assertEquals(Refresh.NONE, LinkStartPolicy.refresh(watched = true, on = false, linkRunning = true))
        assertEquals(Refresh.STOP, LinkStartPolicy.refresh(watched = false, on = true, linkRunning = true))
        assertEquals(Refresh.STOP, LinkStartPolicy.refresh(watched = false, on = false, linkRunning = true))
    }

    private fun afterLoss(
        wasConnected: Boolean = true,
        attempts: Int = 0,
        wifiActive: Boolean = false,
    ) = LinkStartPolicy.afterLoss(wasConnected, attempts, maxAttempts = 3, wifiActive = wifiActive)

    @Test
    fun `camera switched off while connected is not reconnected`() {
        assertEquals(AfterLoss.STOP, afterLoss(wasConnected = true))
        assertEquals(AfterLoss.STOP, afterLoss(wasConnected = true, attempts = 0))
    }

    @Test
    fun `a failed explicit first attempt is retried a bounded number of times`() {
        assertEquals(AfterLoss.RETRY, afterLoss(wasConnected = false, attempts = 1))
        assertEquals(AfterLoss.RETRY, afterLoss(wasConnected = false, attempts = 2))
        assertEquals(AfterLoss.STOP, afterLoss(wasConnected = false, attempts = 3))
    }

    @Test
    fun `wifi never brings bluetooth back even during transfers`() {
        assertEquals(AfterLoss.HOLD, afterLoss(wifiActive = true))
        assertEquals(AfterLoss.HOLD, afterLoss(wasConnected = false, attempts = 1, wifiActive = true))
    }
}
