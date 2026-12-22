package com.allen.vybe

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import com.allen.vybe.browser.BrowserPlaybackService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.content.ContentUris
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin

class Mp3ExportTest {
    @Test fun prefersMp3AndKeepsSameVideoFallbacks() {
        val info = org.json.JSONObject("""{
            "type":"Media","mediaItems":[{"requestedUrl":"https://www.youtube.com/watch?v=YYUH0Chiiis",
            "audio":{"renditions":[
                {"key":"a","mimeType":"audio/webm","urlType":"Media"},
                {"key":"b","mimeType":"audio/mp4","urlType":"Media"},
                {"key":"a","mimeType":"audio/mpeg","urlType":"Media"}
            ]}}]}""")
        assertEquals(listOf("audio/mpeg", "audio/mp4", "audio/webm"),
            audioSources(info, "YYUH0Chiiis").map { it.mime })
        assertTrue(audioSources(info, "aqz-KE-bpKQ").isEmpty())
    }

    @Test fun onlineDownload() = runBlocking {
        val id = InstrumentationRegistry.getArguments().getString("sampleId") ?: return@runBlocking
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val uri = if (InstrumentationRegistry.getArguments().getString("localEncode") == "yes") {
            val sources = lookupAudio(id).filterNot { it.mp3 }
            context.saveSongAudio(id, "VYBE download test", "Test artist", sources)
        } else context.downloadVideoMp3(id, "VYBE download test", "Test artist")
        try {
            val song = context.downloads().single { it.row == ContentUris.parseId(uri) }
            assertEquals(id, song.video)
            assertTrue(song.size > 10000)
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(context, uri, null)
                assertEquals("audio/mpeg", extractor.getTrackFormat(0).getString(MediaFormat.KEY_MIME))
            } finally { extractor.release() }
        } finally {
            context.downloads().find { it.row == ContentUris.parseId(uri) }?.let { context.deleteDownload(it) }
        }
    }

    @Test fun savesPlayableMp3FromGeneratedWav() = runBlocking {
        val ins = InstrumentationRegistry.getInstrumentation()
        val context = ins.targetContext
        ins.uiAutomation.executeShellCommand("am start -W -n com.allen.vybe/.MainActivity").use { p ->
            java.io.FileInputStream(p.fileDescriptor).use { it.readBytes() }
        }
        val sample = File.createTempFile("tone", ".wav", context.cacheDir)
        val rate = 44100
        val frames = rate * 4
        val wav = ByteBuffer.allocate(44 + frames * 2).order(ByteOrder.LITTLE_ENDIAN)
        wav.put("RIFF".toByteArray()).putInt(36 + frames * 2).put("WAVEfmt ".toByteArray())
        wav.putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        wav.put("data".toByteArray()).putInt(frames * 2)
        repeat(frames) { wav.putShort((sin(it * 440.0 * 2 * Math.PI / rate) * 12).toInt().toShort()) }
        sample.writeBytes(wav.array())
        try {
            val uri = context.exportMp3("VYBE encoder test", Uri.fromFile(sample), null)
            var deleted = false
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(context, uri, null)
                val format = extractor.getTrackFormat(0)
                assertEquals("audio/mpeg", format.getString(MediaFormat.KEY_MIME))
                assertTrue(format.getLong(MediaFormat.KEY_DURATION) in 3900000..4200000)
                val row = ContentUris.parseId(uri)
                val song = context.downloads().single { it.row == row }
                println("MediaStore export verified")
                run {
                    val music = (context.applicationContext as MuseApplication).music
                    val imported = song.track()
                    val playlistId = "test-$row"
                    val imports = PlaylistImports(context)
                    try {
                        music.like(imported, true)
                        withTimeout(10000) { music.favourites.first { imported.id in it } }
                        imports.add(playlistId, imported, 0)
                        val restored = PlaylistImports(context).merge(playlistId, emptyList())
                        assertEquals(listOf(imported), restored)
                        withContext(Dispatchers.Main) { music.play(restored, stopAtEnd = true) }
                    } finally {
                        imports.forget(imported.id)
                        music.like(imported, false)
                        withTimeout(10000) { music.favourites.first { imported.id !in it } }
                    }
                    try {
                        withTimeout(90000) {
                            while (!BrowserPlaybackService.latest.playing ||
                                BrowserPlaybackService.latest.videoId != "offline:$row") delay(100)
                        }
                        withContext(Dispatchers.Main) { music.command("pause") }
                        withTimeout(15000) { while (BrowserPlaybackService.latest.playing) delay(100) }
                    } finally {
                        withContext(Dispatchers.Main) { music.command("stop") }
                    }
                }
                context.deleteDownload(song)
                deleted = true
                assertFalse(context.downloads().any { it.row == row })
            } finally {
                extractor.release()
                if (!deleted) context.contentResolver.delete(uri, null, null)
            }
        } finally { sample.delete() }
        Unit
    }
}
