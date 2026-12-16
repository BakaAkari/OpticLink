package io.github.bakaakari.opticlink.offline

import android.content.Context
import android.os.Build
import android.provider.MediaStore
import io.github.bakaakari.opticlink.media.offline.BodyAlbum
import io.github.bakaakari.opticlink.media.offline.LocalFile

/** Lists what is already on the phone in one body's MediaStore folder (plus legacy shared folders). */
internal object LocalAlbumScanner {
    fun scan(context: Context, bodyDir: String, candidates: Set<String>, legacyDirs: List<String> = emptyList()): List<LocalFile> {
        val body = BodyAlbum.normalizeDir(bodyDir)
        val legacy = legacyDirs.map(BodyAlbum::normalizeDir).toSet()
        val wanted = setOf(body) + legacy
        val out = ArrayList<LocalFile>()
        val files = MediaStore.Files.getContentUri("external")
        fun readable(name: String, size: Long, id: Long): Boolean {
            if (size <= 0 || name.lowercase() !in candidates) return false
            val uri = android.content.ContentUris.withAppendedId(files, id)
            return runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use {
                    it.length == size && it.createInputStream().use { stream -> stream.read() >= 0 }
                } == true
            }.getOrDefault(false)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val cols = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns._ID)
                val where = wanted.joinToString(" OR ") { "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?" }
                val args = wanted.map { "$it/" }.toTypedArray()
                context.contentResolver.query(files, cols, where, args, null)?.use { c ->
                    while (c.moveToNext()) {
                        val name = c.getString(0) ?: continue
                        val dir = BodyAlbum.normalizeDir(c.getString(2))
                        if (dir !in wanted) continue
                        if (!readable(name, c.getLong(1), c.getLong(3))) continue
                        out += LocalFile(name, c.getLong(1), inBodyAlbum = dir == body)
                    }
                }
            } else {
                @Suppress("DEPRECATION")
                val data = MediaStore.MediaColumns.DATA
                val cols = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, data, MediaStore.MediaColumns._ID)
                val where = wanted.joinToString(" OR ") { "$data LIKE ?" }
                val args = wanted.map { "%/$it/%" }.toTypedArray()
                context.contentResolver.query(files, cols, where, args, null)?.use { c ->
                    while (c.moveToNext()) {
                        val name = c.getString(0) ?: continue
                        val path = c.getString(2) ?: continue
                        val dir = wanted.firstOrNull { path.lowercase().endsWith("/$it/${name.lowercase()}") } ?: continue
                        if (!readable(name, c.getLong(1), c.getLong(3))) continue
                        out += LocalFile(name, c.getLong(1), inBodyAlbum = dir == body)
                    }
                }
            }
        }
        return out
    }
}
