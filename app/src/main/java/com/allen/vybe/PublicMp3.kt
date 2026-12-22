package com.allen.vybe

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import org.json.JSONObject

private const val SERVICE = "https://app.argonfetch.dev/api"
private val safeKey = Regex("[a-zA-Z0-9_-]{1,256}")

internal fun conversionRequest(id: String): URI {
    require(id.matches(Regex("[A-Za-z0-9_-]{11}")))
    val watch = "https://www.youtube.com/watch?v=$id"
    return URI("$SERVICE/Fetch/GetResource?url=" + URLEncoder.encode(watch, "UTF-8"))
}

internal data class AudioSource(val key: String, val mime: String) {
    val mp3 get() = mime == "audio/mpeg"
    val uri: URI get() {
        require(safeKey.matches(key))
        return URI("$SERVICE/Stream/Media/$key" + if (mp3) "?format=mp3" else "")
    }
}

internal fun audioSources(result: JSONObject, id: String): List<AudioSource> {
    val item = result.optJSONArray("mediaItems")?.optJSONObject(0) ?: return emptyList()
    if (result.optString("type") != "Media" ||
        item.optString("requestedUrl") != "https://www.youtube.com/watch?v=$id") return emptyList()
    val formats = item.optJSONObject("audio")?.optJSONArray("renditions") ?: return emptyList()
    val priority = listOf("audio/mpeg", "audio/mp4", "audio/webm")
    return (0 until formats.length()).mapNotNull { index ->
        val format = formats.optJSONObject(index) ?: return@mapNotNull null
        val key = format.optString("key", "")
        val mime = format.optString("mimeType").substringBefore(';')
        if (format.optString("urlType") == "Media" && key.matches(safeKey) && mime in priority)
            AudioSource(key, mime) else null
    }.sortedBy { priority.indexOf(it.mime) }.distinctBy { it.mime }
}

internal suspend fun lookupAudio(id: String) = withContext(Dispatchers.IO) {
    val connection = conversionRequest(id).toURL().openConnection() as HttpsURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = 15000
        connection.readTimeout = 45000
        connection.setRequestProperty("Accept", "application/json")
        if (connection.responseCode != 200) throw IOException("Lookup failed")
        val body = connection.inputStream.bufferedReader().use { reader ->
            val buffer = CharArray(4096)
            buildString {
                while (true) {
                    ensureActive()
                    val n = reader.read(buffer)
                    if (n < 0) break
                    check(length + n <= 65536)
                    append(buffer, 0, n)
                }
            }
        }
        audioSources(JSONObject(body), id)
    } finally {
        connection.disconnect()
    }
}

internal suspend fun Context.downloadVideoMp3(id: String, title: String, artist: String?): Uri {
    val sources = try {
        lookupAudio(id)
    } catch (_: IOException) {
        delay(1000)
        lookupAudio(id)
    }
    return saveSongAudio(id, title, artist, sources)
}

internal suspend fun Context.saveSongAudio(
    id: String, title: String, artist: String?, sources: List<AudioSource>
): Uri {
    if (sources.isEmpty()) throw AudioImportFailure("No audio available for this song right now.")
    for (source in sources) {
        currentCoroutineContext().ensureActive()
        try {
            return exportMp3(title.ifBlank { id }, null, source.uri, converted = source.mp3,
                videoId = id, artist = artist)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (source == sources.last()) throw error
        }
    }
    error("Missing audio")
}
