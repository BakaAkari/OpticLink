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
        val freshKeys = fresh.mapTo(HashSet()) { it.key }
        val entries = if (end == ListingEnd.END || old == null) {
            fresh.distinctBy { it.key }
        } else {
            fresh.distinctBy { it.key } + old.entries.filter { it.key !in freshKeys }
        }
        val complete = end == ListingEnd.END || (old?.complete == true)
        return BodySnapshot(bodyKey, brand, label, entries, nowMs, complete)
    }

    /** Lumix paging may stop on a page holding nothing new once a complete snapshot and baseline exist. */
    fun canStopPaging(page: List<RemoteEntry>, state: BodyImportState, oldSnapshotComplete: Boolean): Boolean =
        oldSnapshotComplete && state.baselineAtMs != null && page.isNotEmpty() && page.all { it.key in state.knownKeys }

    /**
     * Folds a listing into the ledger. Before any baseline, a complete listing becomes the baseline
     * and nothing is queued. After it, unseen keys are new shots: queued when [autoImport] is on.
     * An authoritative [ListingEnd.END] listing only retires missing automatic work. A card swap must preserve explicit picks.
     */
    fun absorbListing(
        state: BodyImportState,
        listed: List<RemoteEntry>,
        end: ListingEnd,
        autoImport: Boolean,
        nowMs: Long,
    ): BodyImportState {
        val listedKeys = listed.mapTo(LinkedHashSet()) { it.key }
        val pending = if (end == ListingEnd.END && state.autoQueued.isNotEmpty()) {
            dequeue(state, state.autoQueued - listedKeys)
        } else state
        if (state.baselineAtMs == null) {
            val known = state.knownKeys + listedKeys
            return if (end == ListingEnd.END) {
                pending.copy(knownKeys = listedKeys, baselineAtMs = nowMs)
            } else {
                state.copy(knownKeys = known)
            }
        }
        val fresh = listed.filter { it.key !in state.knownKeys && it.key !in state.imported && it.key !in state.queued }
            .map { it.key }
        var queued = pending.queued
        var auto = pending.autoQueued
        if (autoImport && fresh.isNotEmpty()) {
            queued = queued + fresh
            auto = auto + fresh
        }
        val known = state.knownKeys + listedKeys
        return pending.copy(queued = queued, autoQueued = auto, knownKeys = known)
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
