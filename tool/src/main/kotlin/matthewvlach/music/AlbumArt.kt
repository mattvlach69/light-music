package com.matthewvlach.music

import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File

/**
 * Cover art for a song: an image in the album folder (cover.jpg, folder.jpg, front.png…),
 * or else the picture built into the file. Decoded small and kept per album.
 */
object AlbumArt {
    private const val SIZE = 720
    private val cache = object : LinkedHashMap<String, ImageBitmap?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap?>?) = size > 12
    }
    private val folderNames = listOf("cover", "folder", "front", "album", "artwork")

    fun load(track: Track): ImageBitmap? {
        val key = track.albumKey
        synchronized(cache) { if (cache.containsKey(key)) return cache[key] }
        val art = runCatching { folderImage(track.file.parentFile)?.let { decodeFile(it) } }.getOrNull()
            ?: runCatching { embedded(track.file) }.getOrNull()
        synchronized(cache) { cache[key] = art }
        return art
    }

    private fun folderImage(dir: File?): File? {
        val images = dir?.listFiles { f -> f.isFile && f.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp") }
            ?.sortedBy { it.name.lowercase() } ?: return null
        return images.firstOrNull { it.nameWithoutExtension.lowercase() in folderNames } ?: images.firstOrNull()
    }

    private fun decodeFile(f: File): ImageBitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bounds)
        val opts = BitmapFactory.Options().apply { inSampleSize = sample(bounds.outWidth, bounds.outHeight) }
        return BitmapFactory.decodeFile(f.path, opts)?.asImageBitmap()
    }

    private fun embedded(f: File): ImageBitmap? {
        val bytes = MediaMetadataRetriever().run {
            try { setDataSource(f.path); embeddedPicture } finally { release() }
        } ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val opts = BitmapFactory.Options().apply { inSampleSize = sample(bounds.outWidth, bounds.outHeight) }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
    }

    private fun sample(w: Int, h: Int): Int {
        var s = 1
        while (w / (s * 2) >= SIZE && h / (s * 2) >= SIZE) s *= 2
        return s
    }
}
