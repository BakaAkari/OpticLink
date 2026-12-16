package pl.mwgo.ffsync

/**
 * A picture's key on a Fujifilm body: `<MAC>|<captureDate>|<filename>|s<card>`.
 *
 * `<card>` is the physical card ([cardOf]): 0 on single-slot bodies, else 1..3,
 * so the same file name at the same second on two cards is two pictures.
 * Keys stored before had no `|s<card>` part ("legacy"); such a key stands for
 * a listed picture only when exactly one listed picture shares its date and
 * name. When several do, it stands for none, and none of them is brought down
 * on its account: kept, never guessed.
 */
object FujiPhotoKey {

    private const val SLOT_MARK = "|s"

    fun of(address: String, captureDate: String, filename: String, slotStatus: Int): String =
        "$address|$captureDate|$filename$SLOT_MARK${cardOf(slotStatus)}"

    /** Physical card behind a 0xD244 slot status, the same whichever dual-slot mode reported it. */
    fun cardOf(slotStatus: Int): Int = when (slotStatus) {
        1, 3, 5 -> 1
        2, 4, 6 -> 2
        7 -> 3
        else -> slotStatus
    }

    /** The card part, or null for a legacy key. */
    fun cardOfKey(key: String): Int? {
        val mark = key.lastIndexOf(SLOT_MARK)
        if (mark < 0 || key.count { it == '|' } != 3) return null
        return key.substring(mark + SLOT_MARK.length).toIntOrNull()
    }

    fun isSlotted(key: String): Boolean = cardOfKey(key) != null

    /** `<MAC>|<captureDate>|<filename>` without a card: an edit's key is no camera key at all. */
    fun isLegacy(key: String): Boolean =
        !key.startsWith("edit|") && key.count { it == '|' } == 2

    /** The key without its card: what a legacy key of the same picture was. */
    fun base(key: String): String = if (isSlotted(key)) key.substring(0, key.lastIndexOf(SLOT_MARK)) else key

    /** A legacy key with the card it is known to be on, as a stored listing's `slot` tells. */
    fun withSlot(legacyKey: String, slotStatus: Int): String =
        if (isLegacy(legacyKey)) "$legacyKey$SLOT_MARK${cardOf(slotStatus)}" else legacyKey

    fun captureDate(key: String): String? =
        if (isLegacy(key) || isSlotted(key)) key.split('|')[1] else null

    /**
     * What stored keys stand for the [current] listed keys.
     * [alias]: listed key -> stored key of another form (legacy, or another
     * card's copy) when the date and name match exactly one listed picture.
     * [blocked]: listed keys with no record of their own whose date and name a
     * legacy record shares with other listed pictures: not brought down, not
     * deleted, as that record may be any of them.
     */
    class Resolution(val alias: Map<String, String>, val blocked: Set<String>) {
        companion object {
            val NONE = Resolution(emptyMap(), emptySet())
        }
    }

    fun resolve(stored: Collection<String>, current: Collection<String>): Resolution {
        if (stored.isEmpty() || current.isEmpty()) return Resolution.NONE
        val storedSet = stored as? Set<String> ?: stored.toHashSet()
        val currentSet = current as? Set<String> ?: current.toHashSet()
        val currentByBase = currentSet.groupBy(::base)
        val alias = HashMap<String, String>()
        val blocked = HashSet<String>()
        stored.asSequence()
            .filter { it !in currentSet && isLegacy(it) }
            .groupBy(::base)
            .forEach { (b, candidates) ->
                val listed = currentByBase[b] ?: return@forEach
                if (listed.size == 1) {
                    val only = listed[0]
                    if (only !in storedSet) alias[only] = candidates.minOf { it }
                } else if (candidates.any(::isLegacy)) {
                    listed.filterTo(blocked) { it !in storedSet }
                }
            }
        return Resolution(alias, blocked)
    }

    /**
     * For an outer queue holding keys of an earlier form: old -> listed key,
     * only where the old key's date and name match exactly one of [current].
     * Keys left out are kept as they are; they match nothing listed, so are never fetched.
     */
    fun remap(keys: Collection<String>, current: Collection<String>): Map<String, String> {
        if (keys.isEmpty() || current.isEmpty()) return emptyMap()
        val currentSet = current as? Set<String> ?: current.toHashSet()
        val currentByBase = currentSet.groupBy(::base)
        val out = HashMap<String, String>()
        for (key in keys) {
            if (key in currentSet || !isLegacy(key)) continue
            currentByBase[base(key)]?.singleOrNull()?.let { out[key] = it }
        }
        return out
    }
}
