package io.github.bakaakari.opticlink

internal class IdlePolicy {
    private var lastUse = 0L
    private var backgroundSince: Long? = null
    fun touch(now: Long) { lastUse = now }
    fun visible(now: Long, visible: Boolean) {
        backgroundSince = if (visible) null else now
        if (visible) touch(now)
    }

    fun remaining(now: Long, protected: Boolean): Long {
        if (protected) {
            touch(now)
            if (backgroundSince != null) backgroundSince = now
        }
        return backgroundSince?.let { 15_000 - (now - it) } ?: (120_000 - (now - lastUse))
    }
}
