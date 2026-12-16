package io.github.bakaakari.opticlink.media.offline

import io.github.bakaakari.opticlink.api.CameraBrand
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * One file per body under [root]: snapshot + import ledger, written atomically (tmp + rename) so a
 * process death never leaves a half file. A plain tab format keeps it JVM-testable without org.json.
 */
class OfflineStore(private val root: File) {
    data class Record(val snapshot: BodySnapshot?, val state: BodyImportState)

    private val damaged = mutableSetOf<String>()
    private val recovered = mutableSetOf<String>()

    @Synchronized fun damaged(key: String) = key in damaged
    @Synchronized fun recovered(key: String) = key in recovered

    private fun checksum(text: String) = java.util.zip.CRC32().apply { update(text.toByteArray()) }.value

    private fun read(file: File, key: String): Record? = runCatching {
        val text = file.readText()
        val payload = if (text.startsWith("crc32:")) {
            val body = text.substringAfter('\n')
            require(text.substringBefore('\n') == "crc32:" + checksum(body))
            body
        } else text // R19
        OfflineCodec.decode(payload).takeIf { it.state.bodyKey == key && (it.snapshot == null || it.snapshot.bodyKey == key) }
    }.getOrNull()

    @Synchronized
    fun load(bodyKey: String): Record {
        val file = fileFor(bodyKey)
        val backup = File(file.path + ".bak")
        damaged.remove(bodyKey)
        recovered.remove(bodyKey)
        read(file, bodyKey)?.let { return it }
        read(backup, bodyKey)?.let {
            recovered.add(bodyKey)
            return it
        }
        if (file.exists() || backup.exists()) damaged.add(bodyKey)
        return Record(null, BodyImportState(bodyKey))
    }

    @Synchronized
    fun save(record: Record) {
        val key = record.state.bodyKey
        if (key in damaged) throw IOException("Import record damaged")
        root.mkdirs()
        val file = fileFor(key)
        val tmp = File(file.path + ".tmp")
        val text = OfflineCodec.encode(record)
        try {
            tmp.outputStream().use {
                it.write(("crc32:" + checksum(text) + "\n").toByteArray())
                it.write(text.toByteArray())
                it.fd.sync()
            }
            if (file.exists()) {
                val previous = if (key in recovered) ".corrupt" else ".bak"
                if (!file.renameTo(File(file.path + previous))) throw IOException("Cannot preserve old record")
            }
            if (!tmp.renameTo(file)) throw IOException("Cannot replace record")
            recovered.remove(key)
        } finally {
            tmp.delete()
        }
    }

    @Synchronized
    fun delete(bodyKey: String) {
        val file = fileFor(bodyKey)
        for (suffix in listOf(".bak", ".tmp", ".corrupt", "")) File(file.path + suffix).delete()
        recovered.remove(bodyKey)
        damaged.remove(bodyKey)
    }

    private fun fileFor(bodyKey: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(bodyKey.toByteArray(Charsets.UTF_8))
        return File(root, digest.take(12).joinToString("") { "%02x".format(it) } + ".body")
    }
}

internal object OfflineCodec {
    private const val MAGIC = "opticlink-offline\t1"

    fun encode(record: OfflineStore.Record): String = buildString {
        appendLine(MAGIC)
        val s = record.state
        line("state", s.bodyKey, s.baselineAtMs?.toString() ?: "-")
        record.snapshot?.let { snap ->
            line("snapshot", snap.bodyKey, snap.brand.id, snap.label, snap.listedAtMs.toString(), if (snap.complete) "1" else "0")
            snap.entries.forEach { e ->
                val flags = (if (e.isVideo) "v" else "") + (if (e.isRaw) "r" else "")
                val extra = e.extra.entries.joinToString(";") { "${esc(it.key)}=${esc(it.value)}" }
                line("entry", e.key, e.name, e.takenMs.toString(), e.sizeBytes.toString(), flags, extra)
            }
        }
        s.queued.forEach { line("queued", it, if (it in s.autoQueued) "1" else "0", s.queuedSizes[it]?.toString() ?: "-") }
        s.imported.forEach { line("imported", it) }
        s.knownKeys.forEach { line("known", it) }
        s.failures.forEach { (k, n) -> line("fail", k, n.toString()) }
    }

    fun decode(text: String): OfflineStore.Record {
        val lines = text.lineSequence().filter { it.isNotEmpty() }.toList()
        if (lines.firstOrNull() != MAGIC) throw IOException("Unknown offline store format")
        var bodyKey: String? = null
        var baseline: Long? = null
        var snapHead: List<String>? = null
        val entries = ArrayList<RemoteEntry>()
        val queued = ArrayList<String>()
        val sizes = HashMap<String, Long>()
        val auto = HashSet<String>()
        val imported = HashSet<String>()
        val known = HashSet<String>()
        val failures = HashMap<String, Int>()
        for (raw in lines.drop(1)) {
            val f = raw.split('\t').map(::unesc)
            when (f[0]) {
                "state" -> {
                    bodyKey = f[1]
                    baseline = f.getOrNull(2)?.toLongOrNull()
                }
                "snapshot" -> snapHead = f
                "entry" -> entries += RemoteEntry(
                    key = f[1],
                    name = f[2],
                    takenMs = f[3].toLong(),
                    sizeBytes = f[4].toLong(),
                    isVideo = 'v' in f[5],
                    isRaw = 'r' in f[5],
                    extra = f.getOrNull(6).orEmpty().takeIf { it.isNotEmpty() }?.split(';')?.associate { kv ->
                        unesc(kv.substringBefore('=')) to unesc(kv.substringAfter('='))
                    }.orEmpty(),
                )
                "queued" -> {
                    queued += f[1]
                    f.getOrNull(3)?.toLongOrNull()?.let { sizes[f[1]] = it }
                    if (f.getOrNull(2) == "1") auto += f[1]
                }
                "imported" -> imported += f[1]
                "known" -> known += f[1]
                "fail" -> failures[f[1]] = f[2].toInt()
            }
        }
        val key = bodyKey ?: throw IOException("Missing state line")
        val snapshot = snapHead?.let { h ->
            BodySnapshot(
                bodyKey = h[1],
                brand = CameraBrand.fromId(h[2]) ?: throw IOException("Unknown brand ${h[2]}"),
                label = h[3],
                entries = entries,
                listedAtMs = h[4].toLong(),
                complete = h[5] == "1",
            )
        }
        return OfflineStore.Record(snapshot, BodyImportState(key, queued, auto, imported, known, baseline, failures, sizes))
    }

    private fun StringBuilder.line(vararg fields: String) {
        appendLine(fields.joinToString("\t") { esc(it) })
    }

    // Field values may hold anything; only the separators and the escape itself are encoded.
    private fun esc(s: String): String = buildString(s.length) {
        for (c in s) when (c) {
            '%' -> append("%25")
            '\t' -> append("%09")
            '\n' -> append("%0A")
            '\r' -> append("%0D")
            ';' -> append("%3B")
            '=' -> append("%3D")
            else -> append(c)
        }
    }

    private fun unesc(s: String): String {
        if ('%' !in s) return s
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 <= s.lastIndex) {
                out.append(s.substring(i + 1, i + 3).toInt(16).toChar())
                i += 3
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }
}
