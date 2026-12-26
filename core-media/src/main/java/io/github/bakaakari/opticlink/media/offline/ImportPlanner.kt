package io.github.bakaakari.opticlink.media.offline

import io.github.bakaakari.opticlink.api.CameraBrand

/** Pure state transitions of the offline catalogue and per-body import queue. */
object ImportPlanner {
    /** Transfer failures on a live link before a key is parked until queued again by hand. */
    const val MAX_FAILURES = 3

    /** Pin the first observed length. A later listing must not rewrite an existing selection. */
    fun pinSizes(state: BodyImportState, entries: List<RemoteEntry>): BodyImportState {
        if (state.queued.isEmpty()) return state
        val missing = state.queued.toHashSet() - state.queuedSizes.keys
        if (missing.isEmpty()) return state
        val sizes = entries.filter { it.key in missing && it.sizeBytes > 0 }.associate { it.key to it.sizeBytes }
        return if (sizes.isEmpty()) state else state.copy(queuedSizes = state.queuedSizes + sizes)
    }

    /** Merges a newest-first listing into the stored snapshot. */
    fun mergeListing(
        old: BodySnapshot?,
        bodyKey: String,
        brand: CameraBrand,
        label: String,
        fresh: List<RemoteEntry>,
        end: ListingEnd,
        nowMs: Long,
    ): BodySnapshot {
        if (end != ListingEnd.END && old != null) return old.copy(complete = false)
        return BodySnapshot(bodyKey, brand, label, fresh.distinctBy { it.key }, nowMs, end == ListingEnd.END)
    }

    /** A verified directory supersedes both manual and automatic selections. An
     * interrupted read says nothing about absence and must never start a transfer. */
    fun absorbListing(
        state: BodyImportState,
        listed: List<RemoteEntry>,
        end: ListingEnd,
        autoImport: Boolean,
        nowMs: Long,
    ): BodyImportState {
        if (end != ListingEnd.END) return state
        val byKey = listed.associateBy { it.key }
        val current = byKey.keys
        val retained = state.queued.filter { key ->
            val item = byKey[key] ?: return@filter false
            val size = state.queuedSizes[key]
            size == null || item.sizeBytes <= 0 || item.sizeBytes == size
        }
        val selected = retained.toHashSet()
        // A completely different card is a new baseline, not a burst of new captures.
        val baseline = state.baselineAtMs == null || (state.knownKeys.isNotEmpty() && current.none { it in state.knownKeys })
        val newShots = if (!baseline && autoImport) current.filter {
            it !in state.knownKeys && it !in state.imported && it !in state.queued
        } else emptyList()
        return state.copy(
            queued = retained + newShots,
            autoQueued = state.autoQueued.intersect(selected) + newShots,
            imported = state.imported.intersect(current),
            knownKeys = current.toSet(),
            baselineAtMs = if (baseline) nowMs else state.baselineAtMs,
            failures = state.failures.filterKeys { it in selected },
            queuedSizes = state.queuedSizes.filterKeys { it in selected },
        )
    }

    fun plan(state: BodyImportState, onCamera: List<RemoteEntry>, local: List<LocalFile>): ImportPlan {
        val byKey = onCamera.groupBy { it.key }
        val byName = onCamera.groupingBy { it.name.lowercase() }.eachCount()
        val localByName = local.groupBy { it.name.lowercase() }
        val download = ArrayList<RemoteEntry>()
        val alreadyLocal = ArrayList<String>()
        val missing = ArrayList<String>()
        val parked = ArrayList<String>()
        for (key in state.queued.distinct()) {
            val entry = byKey[key]?.singleOrNull()
            when {
                entry == null || state.queuedSizes[key]?.let { it != entry.sizeBytes } == true -> missing += key
                byName[entry.name.lowercase()] == 1 && isLocal(entry, localByName[entry.name.lowercase()].orEmpty()) -> alreadyLocal += key
                (state.failures[key] ?: 0) >= MAX_FAILURES -> parked += key
                else -> download += entry
            }
        }
        return ImportPlan(download, alreadyLocal, missing, parked)
    }

    /** A name alone is not a receipt, even in a per-body folder. */
    fun isLocal(entry: RemoteEntry, local: List<LocalFile>): Boolean =
        entry.sizeBytes > 0 && local.any { it.name.equals(entry.name, ignoreCase = true) && it.sizeBytes == entry.sizeBytes }

    /** A user asking again also lifts a park and forgets an import whose copy may be gone. */
    fun enqueue(state: BodyImportState, keys: List<String>): BodyImportState {
        val add = keys.distinct().filter { it !in state.queued }
        return state.copy(
            queued = state.queued + add,
            autoQueued = state.autoQueued - keys.toSet(),
            imported = state.imported - keys.toSet(),
            failures = state.failures - keys.toSet(),
        )
    }

    fun dequeue(state: BodyImportState, keys: Collection<String>): BodyImportState {
        val drop = keys.toSet()
        return state.copy(
            queued = state.queued.filter { it !in drop },
            autoQueued = state.autoQueued - drop,
            failures = state.failures - drop,
            queuedSizes = state.queuedSizes - drop,
        )
    }

    fun clearQueue(state: BodyImportState): BodyImportState =
        state.copy(queued = emptyList(), autoQueued = emptySet(), failures = emptyMap(), queuedSizes = emptyMap())

    fun markImported(state: BodyImportState, keys: Collection<String>): BodyImportState {
        if (keys.isEmpty()) return state
        val done = keys.toSet()
        return state.copy(
            queued = state.queued.filter { it !in done },
            autoQueued = state.autoQueued - done,
            imported = state.imported + done,
            knownKeys = state.knownKeys + done,
            failures = state.failures - done,
            queuedSizes = state.queuedSizes - done,
        )
    }

    /** A failure caused by the link dropping is not the file's fault and is not counted. */
    fun markFailed(state: BodyImportState, key: String, linkLost: Boolean): BodyImportState {
        if (linkLost || key !in state.queued) return state
        return state.copy(failures = state.failures + (key to (state.failures[key] ?: 0) + 1))
    }
}
