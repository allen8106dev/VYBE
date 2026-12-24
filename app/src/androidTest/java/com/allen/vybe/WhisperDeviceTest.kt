package com.allen.vybe

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WhisperDeviceTest {
    @Test fun bundledModelRecognizesSongAndDoesNotActOnSilence() = runBlocking {
        val ins = InstrumentationRegistry.getInstrumentation()
        val wave = ins.context.assets.open("voice/hey-music-song.wav").use { it.readBytes() }
        val bytes = ByteBuffer.wrap(wave).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        while (String(wave, offset, 4) != "data") offset += 8 + bytes.getInt(offset + 4)
        val audio = ShortArray(bytes.getInt(offset + 4) / 2) { bytes.getShort(offset + 8 + it * 2) }
        WhisperEngine().use { engine ->
            val text = engine.transcribe(ins.targetContext, audio)
            assertTrue("Whisper heard $text", text?.contains("imagine dragons", true) == true)
            // Same utterance's Vosk result, independently verified by WakeRecognitionTest.
            val first = "play believer by imagine dragons"
            val resolved = parseVoiceCommand(chooseTitle(first, text))
            assertTrue("Resolved $resolved from $text", resolved is VoiceCommand.PlaySong &&
                resolved.query.equals("believer by imagine dragons", true))
            val silence = engine.transcribe(ins.targetContext, ShortArray(32000))
            assertEquals("unknown", chooseTitle("unknown", silence))
        }
    }
}
