package pl.mwgo.ffsync

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Three-state photo culling workflow (`PICK` / `REJECT` / `NONE`) persisted by stable
 * [CameraPhotos.Photo.key] in `filesDir/photo-culling.json`.
 *
 * Pure-Kotlin state transitions and JSON serialization are exposed for direct JUnit testing.
 */
object PhotoCulling {

    enum class Flag {
        NONE,
        PICK,
        REJECT,
    }

    private const val FILE = "photo-culling.json"

    @Volatile
    private var loaded = false
    private val flags = LinkedHashMap<String, Flag>()

    // region Pure Kotlin state machine & codec

    fun togglePick(current: Flag): Flag =
        if (current == Flag.PICK) Flag.NONE else Flag.PICK

    fun toggleReject(current: Flag): Flag =
        if (current == Flag.REJECT) Flag.NONE else Flag.REJECT

    fun parseJson(text: String): Map<String, Flag> = runCatching {
        val json = JSONObject(text)
        val out = LinkedHashMap<String, Flag>()
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            when (json.optString(key)) {
                "PICK" -> out[key] = Flag.PICK
                "REJECT" -> out[key] = Flag.REJECT
            }
        }
        out
    }.getOrDefault(emptyMap())

    fun toJson(map: Map<String, Flag>): String {
        val json = JSONObject()
        for ((key, flag) in map) {
            if (flag != Flag.NONE && key.isNotEmpty()) {
                json.put(key, flag.name)
            }
        }
        return json.toString()
    }

    // endregion

    // region Persisted store

    private fun ensureLoadedLocked(context: Context) {
        if (loaded) return
        loaded = true
        val file = File(context.applicationContext.filesDir, FILE)
        if (!file.exists()) return
        runCatching {
            flags.clear()
            flags.putAll(parseJson(file.readText()))
        }
    }

    private fun persistLocked(context: Context) {
        runCatching {
            val dir = context.applicationContext.filesDir
            val target = File(dir, FILE)
            val tmp = File(dir, "$FILE.tmp")
            tmp.writeText(toJson(flags))
            if (!tmp.renameTo(target)) {
                target.writeText(toJson(flags))
                tmp.delete()
            }
        }
    }

    fun flagOf(context: Context, key: String): Flag = synchronized(this) {
        ensureLoadedLocked(context)
        flags[key] ?: Flag.NONE
    }

    fun setFlag(context: Context, key: String, flag: Flag): Flag = synchronized(this) {
        ensureLoadedLocked(context)
        if (flag == Flag.NONE) {
            flags.remove(key)
        } else {
            flags[key] = flag
        }
        persistLocked(context)
        flag
    }

    fun togglePick(context: Context, key: String): Flag = synchronized(this) {
        ensureLoadedLocked(context)
        val next = togglePick(flags[key] ?: Flag.NONE)
        if (next == Flag.NONE) flags.remove(key) else flags[key] = next
        persistLocked(context)
        next
    }

    fun toggleReject(context: Context, key: String): Flag = synchronized(this) {
        ensureLoadedLocked(context)
        val next = toggleReject(flags[key] ?: Flag.NONE)
        if (next == Flag.NONE) flags.remove(key) else flags[key] = next
        persistLocked(context)
        next
    }

    fun retainCard(context: Context, address: String, present: Set<String>) = synchronized(this) {
        ensureLoadedLocked(context)
        if (address.isNotEmpty() && flags.keys.removeAll { it.startsWith("$address|") && it !in present }) {
            persistLocked(context)
        }
    }

    fun snapshot(context: Context): Map<String, Flag> = synchronized(this) {
        ensureLoadedLocked(context)
        LinkedHashMap(flags)
    }

    fun pickedKeys(context: Context): Set<String> = synchronized(this) {
        ensureLoadedLocked(context)
        flags.filterValues { it == Flag.PICK }.keys.toSet()
    }

    fun rejectedKeys(context: Context): Set<String> = synchronized(this) {
        ensureLoadedLocked(context)
        flags.filterValues { it == Flag.REJECT }.keys.toSet()
    }

    // endregion
}
