package com.allen.vybe.browser

import android.content.ContentResolver
import android.content.ContentUris
import android.provider.MediaStore
import android.webkit.WebResourceResponse
import java.util.UUID

/** A per-navigation local document. Neither the file nor its URI is exposed to remote pages. */
internal class OfflineMedia(private val row: Long, autoplay: Boolean) {
    val page = "https://offline.invalid/${UUID.randomUUID()}"
    val audio = "$page/song.mp3"
    val html = """<!doctype html><meta name="referrer" content="no-referrer">
        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; media-src 'self'">
        <audio controls ${if (autoplay) "autoplay" else ""} src="$audio"></audio>"""

    fun open(resolver: ContentResolver, headers: Map<String, String>): WebResourceResponse {
        val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, row)
        val size = resolver.query(uri, arrayOf("_size", "relative_path", "mime_type"), null, null, null)?.use {
            check(it.moveToFirst() && it.getString(1) in setOf("Music/VYBE/", "Music/RiffPlum/") && it.getString(2) == "audio/mpeg")
            it.getLong(0)
        } ?: error("No file")
        val range = headers.entries.firstOrNull { it.key.equals("Range", true) }?.value
        val start = range?.removePrefix("bytes=")?.substringBefore('-')?.toLongOrNull() ?: 0L
        require(start in 0 until size)
        val stream = checkNotNull(resolver.openInputStream(uri))
        try {
            var left = start
            while (left > 0) {
                val n = stream.skip(left)
                check(n > 0)
                left -= n
            }
            val response = mutableMapOf("Cache-Control" to "no-store", "Accept-Ranges" to "bytes",
                "Content-Length" to (size - start).toString())
            if (range != null) response["Content-Range"] = "bytes $start-${size - 1}/$size"
            return WebResourceResponse("audio/mpeg", null, if (range == null) 200 else 206,
                if (range == null) "OK" else "Partial Content", response, stream)
        } catch (e: Exception) {
            stream.close()
            throw e
        }
    }
}
