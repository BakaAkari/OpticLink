package io.github.bakaakari.opticlink.media

import kotlin.math.pow
import kotlin.math.roundToInt

/** Film-style looks as 4x5 colour matrices (Android ColorMatrix layout), blended by strength. */
enum class FilmPreset(val code: String, val zh: String, val en: String) {
    NONE("ORIG", "原片", "Original"),
    CLASSIC_CHROME("CC", "经典正片", "Classic Chrome"),
    VELVIA("VV", "鲜艳正片", "Vivid Slide"),
    ETERNA("ET", "影院低饱和", "Cinema Soft"),
    WARM_NEGATIVE("NG", "暖调负片", "Warm Negative"),
    ACROS("BW", "细腻黑白", "Mono Fine"),
    ;

    /** Full-strength matrix; offsets are in 0..255 units. */
    internal val matrix: FloatArray
        get() = when (this) {
            NONE -> FilmLook.IDENTITY
            CLASSIC_CHROME -> FilmLook.saturation(0.72f).let { s ->
                FilmLook.multiply(floatArrayOf(
                    1.02f, 0f, 0f, 0f, -4f,
                    0f, 1.00f, 0f, 0f, 0f,
                    0f, 0f, 0.94f, 0f, 6f,
                    0f, 0f, 0f, 1f, 0f,
                ), s)
            }
            VELVIA -> FilmLook.multiply(FilmLook.contrast(1.12f), FilmLook.saturation(1.38f))
            ETERNA -> FilmLook.multiply(FilmLook.contrast(0.88f), FilmLook.saturation(0.66f)).also {
                it[4] += 6f; it[9] += 8f; it[14] += 10f
            }
            WARM_NEGATIVE -> FilmLook.multiply(floatArrayOf(
                1.06f, 0.02f, 0f, 0f, 8f,
                0f, 1.01f, 0f, 0f, 4f,
                0f, 0.02f, 0.88f, 0f, -2f,
                0f, 0f, 0f, 1f, 0f,
            ), FilmLook.contrast(0.94f))
            ACROS -> FilmLook.multiply(FilmLook.contrast(1.10f), FilmLook.saturation(0f))
        }
}

enum class FrameStyle { NONE, LIGHT, DARK }

/** Pure edit recipe: rendered by the platform layer, kept testable here. */
data class EditRecipe(
    val preset: FilmPreset = FilmPreset.NONE,
    val strength: Float = 1f,
    val exposureEv: Float = 0f,
    val frame: FrameStyle = FrameStyle.NONE,
) {
    val isIdentity: Boolean
        get() = (preset == FilmPreset.NONE || strength <= 0f) && exposureEv == 0f && frame == FrameStyle.NONE

    fun colorMatrix(): FloatArray = FilmLook.compose(preset, strength, exposureEv)
}

object FilmLook {
    val IDENTITY: FloatArray
        get() = floatArrayOf(
            1f, 0f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f, 0f,
            0f, 0f, 1f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        )

    private const val LR = 0.2126f
    private const val LG = 0.7152f
    private const val LB = 0.0722f

    fun saturation(s: Float): FloatArray {
        val i = 1f - s
        return floatArrayOf(
            LR * i + s, LG * i, LB * i, 0f, 0f,
            LR * i, LG * i + s, LB * i, 0f, 0f,
            LR * i, LG * i, LB * i + s, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        )
    }

    fun contrast(c: Float): FloatArray {
        val t = 128f * (1f - c)
        return floatArrayOf(
            c, 0f, 0f, 0f, t,
            0f, c, 0f, 0f, t,
            0f, 0f, c, 0f, t,
            0f, 0f, 0f, 1f, 0f,
        )
    }

    fun exposure(ev: Float): FloatArray {
        val k = 2f.pow(ev.coerceIn(-3f, 3f))
        return floatArrayOf(
            k, 0f, 0f, 0f, 0f,
            0f, k, 0f, 0f, 0f,
            0f, 0f, k, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        )
    }

    /** a ∘ b: applies b first, then a. */
    fun multiply(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(20)
        for (r in 0 until 4) {
            for (c in 0 until 5) {
                var v = if (c == 4) a[r * 5 + 4] else 0f
                for (k in 0 until 4) v += a[r * 5 + k] * b[k * 5 + c]
                out[r * 5 + c] = v
            }
        }
        return out
    }

    fun lerp(from: FloatArray, to: FloatArray, t: Float): FloatArray {
        val k = t.coerceIn(0f, 1f)
        return FloatArray(20) { from[it] + (to[it] - from[it]) * k }
    }

    fun compose(preset: FilmPreset, strength: Float, exposureEv: Float): FloatArray {
        val look = lerp(IDENTITY, preset.matrix, strength)
        return if (exposureEv == 0f) look else multiply(look, exposure(exposureEv))
    }

    /** Applies a matrix to one 0..255 RGB triple, clamped; used by tests and previews. */
    fun apply(m: FloatArray, r: Int, g: Int, b: Int): Triple<Int, Int, Int> {
        fun ch(row: Int) = (m[row * 5] * r + m[row * 5 + 1] * g + m[row * 5 + 2] * b + m[row * 5 + 4])
            .roundToInt().coerceIn(0, 255)
        return Triple(ch(0), ch(1), ch(2))
    }
}

/** Border geometry: even sides, deeper bottom for a caption, independent of pixel density. */
data class FrameGeometry(val side: Int, val top: Int, val bottom: Int, val outWidth: Int, val outHeight: Int) {
    companion object {
        fun of(width: Int, height: Int): FrameGeometry {
            val base = (minOf(width, height) * 0.045f).roundToInt().coerceAtLeast(8)
            val bottom = (base * 2.6f).roundToInt()
            return FrameGeometry(base, base, bottom, width + base * 2, height + base + bottom)
        }
    }
}

/** What the phone can safely do with a local file, by name alone. */
object LocalMediaRules {
    fun mimeOf(name: String): String = when (LocalMediaClassifier.extensionOf(name)) {
        "jpg", "jpeg" -> "image/jpeg"
        "hif", "heif" -> "image/heif"
        "heic" -> "image/heic"
        "dng" -> "image/x-adobe-dng"
        "raf" -> "image/x-fuji-raf"
        "rw2" -> "image/x-panasonic-rw2"
        "mp4" -> "video/mp4"
        "mov" -> "video/quicktime"
        else -> if (LocalMediaClassifier.isRaw(name)) "application/octet-stream" else "image/*"
    }

    /** Editable = decodable still that is not RAW; RAW only ever travels as the untouched original. */
    fun isEditable(name: String): Boolean =
        !LocalMediaClassifier.isRaw(name) && !LocalMediaClassifier.isVideo(name) &&
            LocalMediaClassifier.extensionOf(name) in LocalMediaClassifier.PHOTO_EXTENSIONS

    /** One MIME for a batch share: exact when uniform, family wildcard when mixed. */
    fun batchMime(names: List<String>): String {
        val mimes = names.map(::mimeOf).distinct()
        return when {
            mimes.size == 1 -> mimes[0]
            names.all { LocalMediaClassifier.isVideo(it) } -> "video/*"
            names.none { LocalMediaClassifier.isVideo(it) } && names.none { LocalMediaClassifier.isRaw(it) } -> "image/*"
            else -> "*/*"
        }
    }

    /** Copy name never collides with the original: DSCF0001.JPG -> DSCF0001_OL_CC.jpg */
    fun editedName(original: String, recipe: EditRecipe): String {
        val stem = original.substringBeforeLast('.').ifBlank { "IMG" }
        val tag = buildString {
            append("_OL")
            if (recipe.preset != FilmPreset.NONE && recipe.strength > 0f) append('_').append(recipe.preset.code)
            when (recipe.frame) {
                FrameStyle.LIGHT -> append("_FL")
                FrameStyle.DARK -> append("_FD")
                FrameStyle.NONE -> Unit
            }
        }
        return "$stem$tag.jpg"
    }
}

/** Camera page arithmetic for append-only paging (Lumix lists newest pages of fixed size). */
object PageMath {
    fun hasMore(total: Int, loaded: Int): Boolean = total > 0 && loaded < total
    fun nextPageIndex(loaded: Int, pageSize: Int): Int = if (pageSize <= 0) 0 else loaded / pageSize
}
