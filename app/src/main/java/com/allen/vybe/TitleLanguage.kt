package com.allen.vybe

import android.content.Context
import java.io.File
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal enum class TitleLanguage(val label: String, val model: String, val hash: String) {
    HINDI("Hindi", "vosk-model-small-hi-0.22", "7c50a10866889f0ac21d912c20537a055a597ed09fc1d3e5bcd798f9f0017e48"),
    SPANISH("Spanish", "vosk-model-small-es-0.42", "09b239888f633ef2f0b4e09736e3d9936acfd810bc65d53fad45261762c6511f");

    fun directory(context: Context) = File(context.noBackupFilesDir, model)
    fun ready(context: Context) = File(directory(context), "ready").isFile

    suspend fun download(context: Context) = withContext(Dispatchers.IO) {
        val archive = File.createTempFile(model, ".zip", context.cacheDir)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val connection = URL("https://alphacephei.com/vosk/models/$model.zip").openConnection()
            connection.connectTimeout = 15000
            connection.readTimeout = 30000
            connection.getInputStream().use { input ->
                archive.outputStream().use { out ->
                    val buffer = ByteArray(32768)
                    var total = 0L
                    while (true) {
                        ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        check(total <= 50_000_000)
                        digest.update(buffer, 0, n)
                        out.write(buffer, 0, n)
                    }
                }
            }
            check(digest.digest().joinToString("") { "%02x".format(it) } == hash)
            val root = directory(context)
            root.mkdirs()
            ZipInputStream(archive.inputStream().buffered()).use { zip ->
                while (true) {
                    ensureActive()
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val file = File(root, entry.name.removePrefix("$model/"))
                    check(file.canonicalPath.startsWith(root.canonicalPath + File.separator))
                    file.parentFile?.mkdirs()
                    file.outputStream().use { zip.copyTo(it) }
                }
            }
            File(root, "ready").writeText("1")
        } finally {
            archive.delete()
        }
    }

    companion object {
        fun requested(text: String): TitleLanguage? {
            val language = Regex("""(?:please )?play (?:a |the )?(hindi|spanish) (?:song|track)""")
                .matchEntire(text.lowercase())?.groupValues?.get(1) ?: return null
            return entries.firstOrNull { it.label.equals(language, true) }
        }
    }
}
