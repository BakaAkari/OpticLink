package io.github.bakaakari.opticlink.offline

import io.github.bakaakari.opticlink.media.offline.BodyImportState
import io.github.bakaakari.opticlink.media.offline.RemoteEntry
import pl.mwgo.ffsync.FujiPhotoKey

/** Do not remap a slotted key to a lookalike from the other card. */
internal fun migrateFujiQueue(old: BodyImportState, live: List<RemoteEntry>): BodyImportState {
    val legacy = (old.knownKeys + old.queued + old.imported).filterTo(HashSet(), FujiPhotoKey::isLegacy)
    if (legacy.isEmpty()) return old
    val candidates = live.groupBy { FujiPhotoKey.base(it.key) }
    val mapping = legacy.mapNotNull { key ->
        val item = candidates[key]?.singleOrNull() ?: return@mapNotNull null
        if (key in old.queued && (old.queuedSizes[key] != item.sizeBytes || item.sizeBytes <= 0)) return@mapNotNull null
        key to item.key
    }.toMap()
    fun mapped(key: String) = mapping[key] ?: key
    val queued = old.queued.map(::mapped).distinct()
    val manual = old.queued.filterNot { it in old.autoQueued }.mapTo(HashSet(), ::mapped)
    // A format change must not make previously listed photos look newly captured.
    val known = old.knownKeys.mapTo(HashSet(), ::mapped)
    live.filter { FujiPhotoKey.base(it.key) in legacy }.mapTo(known) { it.key }
    return old.copy(
        queued = queued,
        autoQueued = old.autoQueued.mapTo(HashSet(), ::mapped) - manual,
        imported = old.imported.mapTo(HashSet(), ::mapped) - queued.toSet(),
        knownKeys = known,
        failures = old.failures.mapKeys { mapped(it.key) },
        queuedSizes = old.queuedSizes.mapKeys { mapped(it.key) },
    )
}
