package pl.mwgo.ffsync

/**
 * Who may open a link to the camera: only the user. Presence (background scan,
 * companion, ACL broadcasts), switching bodies and the camera going off never
 * start or restart one; only an explicit start (pairing, the Bluetooth button,
 * the gallery's connect) does, and a transfer may reuse Wi-Fi only. Pure, so each rule is checked on the JVM.
 */
object LinkStartPolicy {

    enum class Refresh {
        /** The link runs and owns the notification: left alone. */
        NONE,
        /** No link: the plain "camera on" notification. */
        SHOW,
        HIDE,
        /** The camera is no longer watched: the running link ends. */
        STOP,
    }

    /** What presence news does; it never starts the link. */
    fun refresh(watched: Boolean, on: Boolean, linkRunning: Boolean): Refresh = when {
        linkRunning -> if (watched) Refresh.NONE else Refresh.STOP
        watched && on -> Refresh.SHOW
        else -> Refresh.HIDE
    }

    enum class AfterLoss {
        /** A first attempt the user asked for failed: tried again a few times. */
        RETRY,
        /** On the camera's Wi-Fi with nothing moving: stays, but does not reconnect by itself. */
        HOLD,
        STOP,
    }

    /**
     * After the Bluetooth link went down. A link that was up and dropped, the
     * camera switched off, is never re-established on its own.
     */
    fun afterLoss(
        wasConnected: Boolean,
        attempts: Int,
        maxAttempts: Int,
        wifiActive: Boolean,
    ): AfterLoss = when {
        wifiActive -> AfterLoss.HOLD
        !wasConnected && attempts < maxAttempts -> AfterLoss.RETRY
        else -> AfterLoss.STOP
    }
}
