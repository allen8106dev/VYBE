package com.allen.vybe

import android.content.ContentValues
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.*
import java.io.File
import java.io.OutputStream
import java.net.URI
import java.nio.ByteOrder
import javax.net.ssl.HttpsURLConnection

internal class AudioImportFailure(message: String) : Exception(message)

internal object Mp3Encoder {
    init { System.loadLibrary("vybe_audio") }
    external fun open(rate: Int, channels: Int): Long
    external fun encode(handle: Long, pcm: ShortArray, samples: Int, output: ByteArray): Int
    external fun close(handle: Long)
}

internal fun mediaLink(value: String): URI {
    val uri = URI(value.trim())
    require(uri.scheme == "https" && uri.host != null && uri.userInfo == null && uri.port in listOf(-1, 443))
    return uri
}

private suspend fun fetchFile(uri: URI, file: File, progress: (Int) -> Unit) {
    val connection = uri.toURL().openConnection() as HttpsURLConnection
    val limit = 256L * 1024 * 1024
    try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 15000
        connection.readTimeout = 20000
        val code = connection.responseCode
        if (code != 200) throw AudioImportFailure("File download failed (HTTP $code). Try again later.")
        check(connection.contentLengthLong <= limit)
        val type = connection.contentType.orEmpty().substringBefore(';')
        check(type.startsWith("audio/") || type.startsWith("video/") || type == "application/octet-stream")
        connection.inputStream.use { input ->
            file.outputStream().use { output ->
                var last = 0
                val size = connection.contentLengthLong
                var total = 0L
                val bytes = ByteArray(65536)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(bytes)
                    if (n < 0) break
                    total += n
                    check(total <= limit)
                    output.write(bytes, 0, n)
                    if (size < 0 && total / 1048576 > last) {
                        last = (total / 1048576).toInt()
                        withContext(Dispatchers.Main) { progress(-last) }
                    } else if (size > 0) {
                        val percent = (total * 100 / size).toInt().coerceAtMost(100)
                        if (percent != last) {
                            last = percent
                            withContext(Dispatchers.Main) { progress(percent) }
                        }
                    }
                }
                check(connection.contentLengthLong < 0 || total == connection.contentLengthLong)
            }
        }
    } finally { connection.disconnect() }
}

internal suspend fun Context.exportMp3(title: String, local: Uri?, remote: URI?, converted: Boolean = false, videoId: String? = null, artist: String? = null, progress: (Int) -> Unit = {}): Uri = withContext(Dispatchers.IO) {
    val extractor = MediaExtractor()
    val temp = if (remote != null) File.createTempFile("export", ".media", cacheDir) else null
    try {
        if (remote != null && temp != null) {
            fetchFile(remote, temp, progress)
            extractor.setDataSource(temp.absolutePath)
        } else extractor.setDataSource(this@exportMp3, requireNotNull(local), null)
        val index = (0 until extractor.trackCount).first {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        }
        extractor.selectTrack(index)
        if (converted) {
            val format = extractor.getTrackFormat(index)
            check(extractor.trackCount == 1 && format.getString(MediaFormat.KEY_MIME) == "audio/mpeg" &&
                format.getLong(MediaFormat.KEY_DURATION) > 0 && extractor.sampleSize > 0) {
                "Invalid MP3 response"
            }
        }
        val name = title.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_").trim(' ', '.').take(60).ifBlank { "RiffPlum" }
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "$name.mp3")
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg")
            put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/RiffPlum")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val dest = checkNotNull(contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values))
        val row = android.content.ContentUris.parseId(dest)
        val metadata = getSharedPreferences("download_metadata", 0)
        try {
            checkNotNull(contentResolver.openOutputStream(dest)).buffered().use {
                if (converted) {
                    // Avoid a second lossy encode of the MP3 returned by the service.
                    checkNotNull(temp).inputStream().use { source -> source.copyTo(it) }
                } else encodeAudio(extractor, extractor.getTrackFormat(index), it)
            }
            currentCoroutineContext().ensureActive()
            // Associate the track before publishing the row to Downloads observers.
            if (videoId != null) metadata.edit().putString("video$row", videoId)
                .putString("artist$row", artist).apply()
            values.clear()
            values.put(MediaStore.Audio.Media.IS_PENDING, 0)
            check(contentResolver.update(dest, values, null, null) == 1)
            dest
        } catch (e: Throwable) {
            if (videoId != null) metadata.edit().remove("video$row").remove("artist$row").apply()
            contentResolver.delete(dest, null, null)
            throw e
        }
    } finally {
        extractor.release()
        temp?.delete()
    }
}

private suspend fun encodeAudio(source: MediaExtractor, format: MediaFormat, stream: OutputStream) {
    val decoder = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
    var encoder = 0L
    val pcm = ShortArray(8192)
    val bytes = ByteArray(20000)
    fun write(count: Int) {
        val size = Mp3Encoder.encode(encoder, pcm, count, bytes)
        check(size >= 0)
        stream.write(bytes, 0, size)
    }
    try {
        decoder.configure(format, null, null, 0)
        decoder.start()
        val info = MediaCodec.BufferInfo()
        var finished = false
        var idle = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            check(++idle < 1500)
            if (!finished) {
                val slot = decoder.dequeueInputBuffer(10000)
                if (slot >= 0) {
                    val size = source.readSampleData(checkNotNull(decoder.getInputBuffer(slot)), 0)
                    finished = size < 0
                    decoder.queueInputBuffer(slot, 0, size.coerceAtLeast(0), source.sampleTime.coerceAtLeast(0),
                        if (finished) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    if (!finished) source.advance()
                }
            }
            val slot = decoder.dequeueOutputBuffer(info, 10000)
            if (slot < 0) continue
            idle = 0
            if (info.size > 0) {
                val output = decoder.getOutputFormat(slot)
                if (encoder == 0L) {
                    val channels = output.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    require(channels in 1..2)
                    require(output.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT) == AudioFormat.ENCODING_PCM_16BIT)
                    encoder = Mp3Encoder.open(output.getInteger(MediaFormat.KEY_SAMPLE_RATE), channels)
                    check(encoder != 0L)
                }
                val buffer = checkNotNull(decoder.getOutputBuffer(slot)).order(ByteOrder.nativeOrder()).asShortBuffer()
                while (buffer.hasRemaining()) {
                    val n = minOf(pcm.size, buffer.remaining())
                    buffer.get(pcm, 0, n)
                    write(n)
                }
            }
            decoder.releaseOutputBuffer(slot, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        check(encoder != 0L)
        write(0)
    } finally {
        if (encoder != 0L) Mp3Encoder.close(encoder)
        decoder.release()
    }
}
