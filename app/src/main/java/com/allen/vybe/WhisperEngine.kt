package com.allen.vybe

import android.content.Context
import androidx.annotation.Keep
import java.io.File
import java.security.MessageDigest
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal enum class WhisperSize(val filename: String, val bytes: Long, val hash: String) {
    BASE("ggml-base-q5_1.bin", 59707625, "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898"),
    SMALL("ggml-small-q5_1.bin", 190085487, "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb");

    fun file(context: Context) = File(context.noBackupFilesDir, filename)

    suspend fun install(context: Context, progress: (Int) -> Unit = {}) = withContext(Dispatchers.IO) {
        val target = file(context)
        if (target.length() == bytes) return@withContext
        val temp = File.createTempFile("speech-", ".part", context.noBackupFilesDir)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val stream = if (this@WhisperSize == BASE) context.assets.open("voice/$filename")
            else URL("https://huggingface.co/ggerganov/whisper.cpp/resolve/main/$filename")
                .openConnection().apply { connectTimeout = 15000; readTimeout = 30000 }.getInputStream()
            stream.use { input ->
                temp.outputStream().use { output ->
                    val buf = ByteArray(65536)
                    var total = 0L
                    var percent = 0
                    while (true) {
                        ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        check(total <= bytes)
                        digest.update(buf, 0, n)
                        output.write(buf, 0, n)
                        val current = (total * 100 / bytes).toInt()
                        if (current != percent) { percent = current; progress(current) }
                    }
                }
            }
            check(temp.length() == bytes && digest.digest().joinToString("") { "%02x".format(it) } == hash)
            check(temp.renameTo(target))
        } finally { temp.delete() }
    }
}

/** Owned by one serial inference worker. Never free a context while decode is running. */
@Keep
internal class WhisperEngine : AutoCloseable {
    private external fun open(path: String): Long
    private external fun release(handle: Long)
    private external fun decode(handle: Long, samples: ShortArray, threads: Int): ByteArray?
    private var handle = 0L
    private var loaded: WhisperSize? = null

    suspend fun transcribe(context: Context, samples: ShortArray): String? {
        if (samples.none { it > 100 || it < -100 }) return null
        val size = if (context.getSharedPreferences("voice", 0).getBoolean("whisperSmall", false) &&
            WhisperSize.SMALL.file(context).length() == WhisperSize.SMALL.bytes) WhisperSize.SMALL else WhisperSize.BASE
        if (loaded != size) {
            close()
            System.loadLibrary("riff_whisper")
            size.install(context)
            handle = open(size.file(context).absolutePath)
            check(handle != 0L)
            loaded = size
        }
        return decode(handle, samples, Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
            ?.decodeToString()?.trim()?.take(200)
    }

    override fun close() {
        if (handle != 0L) release(handle)
        handle = 0
        loaded = null
    }
}
