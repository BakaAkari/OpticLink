package io.github.bakaakari.lumixlink.protocol

/**
 * Pure (JVM-testable) photo culling workflow: Pick (★) / Reject (✕) flags,
 * gallery filtering, and one-tap "Download Picks" candidate selection.
 */
enum class CullFlag { NONE, PICK, REJECT }

enum class GalleryFilterKind { ALL, PICK, JPG, RAW, VIDEO }

object PhotoCulling {
    fun togglePick(flags: Map<String, CullFlag>, id: String): Map<String, CullFlag> {
        val next = LinkedHashMap(flags)
        if (next[id] == CullFlag.PICK) next.remove(id) else next[id] = CullFlag.PICK
        return next
    }

    fun toggleReject(flags: Map<String, CullFlag>, id: String): Map<String, CullFlag> {
        val next = LinkedHashMap(flags)
        if (next[id] == CullFlag.REJECT) next.remove(id) else next[id] = CullFlag.REJECT
        return next
    }

    fun flagOf(flags: Map<String, CullFlag>, id: String): CullFlag = flags[id] ?: CullFlag.NONE

    fun filter(
        items: List<MediaItem>,
        kind: GalleryFilterKind,
        flags: Map<String, CullFlag>,
    ): List<MediaItem> = when (kind) {
        GalleryFilterKind.ALL -> items
        GalleryFilterKind.PICK -> items.filter { flags[it.id] == CullFlag.PICK }
        GalleryFilterKind.JPG -> items.filter { it.hasJpg }
        GalleryFilterKind.RAW -> items.filter { it.hasRaw }
        GalleryFilterKind.VIDEO -> items.filter { it.kind == MediaKind.VIDEO }
    }

    fun pickedCount(items: List<MediaItem>, flags: Map<String, CullFlag>): Int =
        items.count { flags[it.id] == CullFlag.PICK }

    /** Selects picked items that have not yet been downloaded locally. */
    fun pendingPicks(
        items: List<MediaItem>,
        flags: Map<String, CullFlag>,
        downloadedIds: Set<String>,
    ): List<MediaItem> = items.filter { flags[it.id] == CullFlag.PICK && it.id !in downloadedIds }

    /** Compact pipe-delimited persistence encoding (`id=P;id2=R`). */
    fun encode(flags: Map<String, CullFlag>): String =
        flags.entries.mapNotNull { (id, f) ->
            when (f) {
                CullFlag.PICK -> "$id=P"
                CullFlag.REJECT -> "$id=R"
                CullFlag.NONE -> null
            }
        }.joinToString(";")

    fun decode(raw: String?): Map<String, CullFlag> {
        if (raw.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, CullFlag>()
        for (entry in raw.split(';')) {
            val idx = entry.lastIndexOf('=')
            if (idx <= 0 || idx >= entry.lastIndex) continue
            val id = entry.substring(0, idx)
            val flag = when (entry.substring(idx + 1)) {
                "P" -> CullFlag.PICK
                "R" -> CullFlag.REJECT
                else -> continue
            }
            out[id] = flag
        }
        return out
    }
}
