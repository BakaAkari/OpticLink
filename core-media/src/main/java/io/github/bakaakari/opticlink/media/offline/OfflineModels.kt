package io.github.bakaakari.opticlink.media.offline

import io.github.bakaakari.opticlink.api.CameraBrand

/**
 * One file on a camera card as last listed, kept for offline culling.
 * [key] is the driver's own stable key (Fuji `address|date|name`, Lumix `id|title|date`), so an
 * offline entry and its live counterpart are always the same picture. [name] is the file name the
 * import would write locally; [extra] carries brand payload (Lumix resource URLs) to rebuild items.
 */
data class RemoteEntry(
    val key: String,
    val name: String,
    val takenMs: Long,
    val sizeBytes: Long,
    val isVideo: Boolean,
    val isRaw: Boolean,
    val extra: Map<String, String> = emptyMap(),
)

/** Last known card directory of one identified body, newest first. */
data class BodySnapshot(
    val bodyKey: String,
    val brand: CameraBrand,
    val label: String,
    val entries: List<RemoteEntry>,
    val listedAtMs: Long,
    /** Whether [entries] once covered the whole card (an interrupted relisting keeps the older tail). */
    val complete: Boolean,
)

/**
 * Persistent import ledger of one body.
 * [queued] is ordered (first imported first) and survives disconnects; [autoQueued] marks those the
 * incremental sync added. Auto import only ever considers keys outside [knownKeys], and only once a
 * complete listing has set [baselineAtMs]: pictures already on the card at first contact are never
 * pulled down unasked.
 */
data class BodyImportState(
    val bodyKey: String,
    val queued: List<String> = emptyList(),
    val autoQueued: Set<String> = emptySet(),
    val imported: Set<String> = emptySet(),
    val knownKeys: Set<String> = emptySet(),
    val baselineAtMs: Long? = null,
    val failures: Map<String, Int> = emptyMap(),
    val queuedSizes: Map<String, Long> = emptyMap(),
)

/** A file already on the phone; [inBodyAlbum] when it sits in this body's own MediaStore folder. */
data class LocalFile(val name: String, val sizeBytes: Long, val inBodyAlbum: Boolean)

enum class ListingEnd {
    /** Paged to the oldest file: the listing is the whole card. */
    END,

    /** Stopped on a page of already-known keys while the stored snapshot was complete. */
    KNOWN_TAIL,

    /** Cut short (link lost, cancelled): only the newest part is fresh. */
    INTERRUPTED,
}

data class ImportPlan(
    /** Queued entries to fetch now, in queue order. */
    val download: List<RemoteEntry>,
    /** Queued keys whose copy is already on the phone: mark imported without a transfer. */
    val alreadyLocal: List<String>,
    /** Queued keys absent from the current listing. */
    val missing: List<String>,
    /** Queued keys parked after too many failures, until the user queues them again. */
    val parked: List<String>,
)
