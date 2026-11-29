package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import org.json.JSONObject

/** Stored instead of a bitmap so a named project can reopen the exact artwork revision. */
data class RegularStickerRef(val pack: String, val artwork: String) {
    init {
        require(pack.matches(packToken) &&
            artwork.matches(if (pack == RegularCustomStickerStore.PACK_ID) customToken else artworkToken))
    }

    private companion object {
        val packToken = Regex("[a-z][a-z0-9-]{0,47}")
        val customToken = Regex("[0-9a-f]{64}")
        val artworkToken = Regex("[0-9a-f]{2,6}(?:-[0-9a-f]{2,6}){0,7}")
    }
}

/** Direct, bounded access to the signed app's single offline PNG package. */
internal class RegularStickerLibrary private constructor(
    private val assets: AssetManager,
    val categories: List<String>,
    val entries: List<Entry>
) {
    data class Entry internal constructor(
        val ref: RegularStickerRef,
        val name: String,
        val category: String,
        internal val searchable: String,
        internal val offset: Long,
        internal val length: Int,
        internal val sha256: String,
        val width: Int,
        val height: Int
    )

    private val byRef = entries.associateBy(Entry::ref)
    private val bitmaps = object : LruCache<Pair<RegularStickerRef, Int>, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: Pair<RegularStickerRef, Int>, value: Bitmap): Int = value.allocationByteCount
    }

    fun query(text: String, category: String?): List<Entry> {
        if (category != null && category !in categories) return emptyList()
        val words = normalized(text.take(100)).split(' ').filter(String::isNotBlank)
        return entries.filter { entry -> (category == null || entry.category == category) &&
            words.all { it in entry.searchable } }
    }

    fun entry(ref: RegularStickerRef): Entry? = byRef[ref]

    /** Borrowed immutable bitmap. The renderer must leave it untouched. */
    fun bitmap(ref: RegularStickerRef, thumbnail: Boolean, checkActive: () -> Unit = {}): Bitmap {
        val item = byRef[ref] ?: throw IOException("This sticker revision is unavailable.")
        val sample = if (thumbnail) 4 else 1
        val key = ref to sample
        checkActive()
        bitmaps.get(key)?.let { return it }
        val png = slice(item.offset, item.length, checkActive)
        if (sha(png) != item.sha256) throw IOException("The offline sticker failed its artwork hash.")
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(png, 0, png.size, options)
            ?: throw IOException("The offline sticker could not be decoded.")
        try {
            checkActive()
            if (decoded.width != item.width / sample || decoded.height != item.height / sample || !decoded.hasAlpha()) {
                throw IOException("The offline sticker has unexpected dimensions or coverage.")
            }
            bitmaps.put(key, decoded)
            return decoded
        } catch (failure: Throwable) {
            decoded.recycle()
            throw failure
        }
    }

    fun attributionText(): String = assets.open(LICENSE_ASSET, AssetManager.ACCESS_STREAMING).use {
        val bytes = exactBytes(it, LICENSE_BYTES) {}
        if (it.read() != -1 || sha(bytes) != LICENSE_SHA) throw IOException("The sticker attribution is unavailable.")
        String(bytes, Charsets.UTF_8)
    }

    private fun slice(offset: Long, length: Int, checkActive: () -> Unit): ByteArray {
        require(offset in 0..PACK_BYTES && length in 1..MAX_PNG_BYTES && offset <= PACK_BYTES - length)
        return assets.openFd(PACK_ASSET).use { descriptor ->
            if (descriptor.length != PACK_BYTES) throw IOException("The offline sticker pack has the wrong length.")
            descriptor.createInputStream().use { input ->
                var remaining = offset
                while (remaining > 0) {
                    checkActive()
                    val skipped = input.skip(remaining)
                    if (skipped > 0) remaining -= skipped
                    else {
                        if (input.read() == -1) throw IOException("The offline sticker file is incomplete.")
                        remaining--
                    }
                }
                exactBytes(input, length, checkActive)
            }
        }
    }

    companion object {
        const val PACK_ID = "fluent-3d-v1"
        const val PACK_ASSET = "regular/stickers/fluent-3d-v1.gzst"
        const val MANIFEST_ASSET = "regular/stickers/index-v1.json"
        const val LICENSE_ASSET = "regular/stickers/FLUENT_MIT.txt"
        const val PACK_BYTES = 16_401_054L
        const val PACK_SHA = "57bc0947397650ff3b8a75cee93ef147b13056450d7e37c445293a050ef28bcf"
        private const val MANIFEST_SHA = "c892a1c73d010e1683f660562804cc719dae8a7da3081aa00fc06c900ade2cd4"
        private const val MANIFEST_BYTES = 355_471
        private const val LICENSE_SHA = "c2cfccb812fe482101a8f04597dfc5a9991a6b2748266c47ac91b6a5aae15383"
        private const val LICENSE_BYTES = 1_141
        private const val MAX_PNG_BYTES = 64 * 1024
        private const val COUNT = 500
        private val header = byteArrayOf(71, 90, 83, 84, 1, 0, 0, 0)
        private val marks = Regex("\\p{M}+")
        private val words = Regex("[^\\p{L}\\p{N}]+")
        private val shaFormat = Regex("[0-9a-f]{64}")
        @Volatile private var cached: RegularStickerLibrary? = null

        fun load(context: Context, checkActive: () -> Unit = {}): RegularStickerLibrary {
            checkActive()
            cached?.let { return it }
            return synchronized(this) {
                cached ?: parse(context.applicationContext.assets, checkActive).also { cached = it }
            }
        }

        private fun parse(assets: AssetManager, checkActive: () -> Unit): RegularStickerLibrary {
            val index = assets.open(MANIFEST_ASSET, AssetManager.ACCESS_STREAMING).use {
                val data = exactBytes(it, MANIFEST_BYTES, checkActive)
                if (it.read() != -1 || sha(data) != MANIFEST_SHA) throw IOException("The sticker manifest failed verification.")
                JSONObject(String(data, Charsets.UTF_8))
            }
            require(index.getString("schema") == "gz-regular-stickers-1" &&
                index.getString("id") == PACK_ID && index.getString("asset") == PACK_ASSET &&
                index.getString("licenseAsset") == LICENSE_ASSET &&
                index.getInt("count") == COUNT && index.getLong("bytes") == PACK_BYTES &&
                index.getString("sha256") == PACK_SHA)
            val groups = index.getJSONArray("categories")
            require(groups.length() == 5)
            val categories = List(groups.length()) { groups.getJSONObject(it).getString("name") }
            require(categories.distinct().size == categories.size)
            val rows = index.getJSONArray("artwork")
            require(rows.length() == COUNT)
            var expectedOffset = header.size.toLong()
            val items = List(COUNT) { i ->
                checkActive()
                val row = rows.getJSONObject(i)
                val name = row.getString("name")
                val category = row.getString("category")
                val location = row.getLong("offset")
                val length = row.getInt("length")
                val digest = row.getString("sha256")
                val width = row.getInt("width")
                val height = row.getInt("height")
                val keys = row.getJSONArray("keywords")
                require(name.length in 1..100 && category in categories && location == expectedOffset &&
                    length in 1..MAX_PNG_BYTES && width == 256 && height == 256 && shaFormat.matches(digest) &&
                    keys.length() <= 36)
                expectedOffset += length
                val phrase = name + " " + List(keys.length()) { keys.getString(it).take(80) }.joinToString(" ")
                Entry(RegularStickerRef(PACK_ID, row.getString("id")), name, category, normalized(phrase),
                    location, length, digest, width, height)
            }
            require(expectedOffset == PACK_BYTES && items.map { it.ref }.distinct().size == COUNT &&
                items.map { it.sha256 }.distinct().size == COUNT)
            for (i in categories.indices) {
                require(items.count { it.category == categories[i] } == groups.getJSONObject(i).getInt("count"))
            }
            val library = RegularStickerLibrary(assets, categories, items)
            if (!library.slice(0, header.size, checkActive).contentEquals(header)) {
                throw IOException("The sticker pack format is unsupported.")
            }
            return library
        }

        private fun exactBytes(input: InputStream, length: Int, checkActive: () -> Unit): ByteArray {
            val bytes = ByteArray(length)
            var at = 0
            while (at < bytes.size) {
                checkActive()
                val read = input.read(bytes, at, minOf(32 * 1024, bytes.size - at))
                if (read <= 0) throw IOException("A bundled sticker resource is incomplete.")
                at += read
            }
            return bytes
        }

        private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }

        private fun normalized(text: String): String =
            Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFKD)
                .replace(marks, "").replace(words, " ").trim()
    }
}
