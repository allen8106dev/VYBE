package com.allen.vybe

import org.junit.Assert.*
import org.junit.Test

class VoiceIntentModelTest {
    @Test fun ordinarySpeechIsNotASongOrACommand() {
        for (text in listOf("how was your day", "blue skies today", "don't lower volume",
            "I said pause", "maybe turn it up", "the volume went up", "stop by the store",
            "lower the blinds", "increase or decrease volume", "playful people", "Believer",
            "can you hear me", "don't play that", "less", "slightly", "more", "paws", ""))
            assertEquals(text, VoiceCommand.Unknown, parseVoiceCommand(text))
        assertEquals(VoiceCommand.PlaySong("Road Trip"), parseVoiceCommand("Road Trip", allowTitle = true))
    }

    @Test fun titleAndCommandBoundaries() {
        for (title in listOf("Something", "Blue Monday", "Turn It Down", "Lower the Volume", "Don't Stop Me Now"))
            assertEquals(title, VoiceCommand.PlaySong(title), parseVoiceCommand("play $title"))
        assertEquals(VoiceCommand.SeekBy(30000), parseVoiceCommand("skip thirty seconds"))
        assertEquals(VoiceCommand.SkipTracks(2), parseVoiceCommand("skip two songs"))
        assertEquals(VoiceCommand.Ask(null), parseVoiceCommand("play a song"))
    }

    @Test fun uncertainSpeechNeedsAgreement() {
        assertEquals("hey music play Something", recognizedSpeech("hey music blue Something", listOf("hey music play [unk]")))
        assertEquals("play Bailamos", recognizedSpeech("clay Bailamos", listOf("play Bailamos")))
        assertEquals("blue sky", recognizedSpeech("blue sky", listOf("play song")))
        assertEquals("the weather", recognizedSpeech("the weather", listOf("hey music pause")))
        assertEquals("pause the music", recognizedSpeech("cause the music", listOf("pause the music")))
        assertEquals("cause the music", recognizedSpeech("cause the music", emptyList()))
        assertEquals("pause", recognizedSpeech("paws", listOf("pause")))
    }

    @Test fun conversationalVolume() {
        for (text in listOf("reduce volume", "slightly lower volume", "could you lower the volume a little please",
            "make it a tiny bit quieter", "turn it down a notch", "the music is too loud", "decrease the volume",
            "lower the volum", "bring the volume down"))
            assertEquals(text, VoiceCommand.Volume(false), parseVoiceCommand(text))
        for (text in listOf("increase volume", "raise the volume", "make the music slightly louder", "it's too quiet"))
            assertEquals(text, VoiceCommand.Volume(true), parseVoiceCommand(text))
        assertEquals(VoiceCommand.Volume(false, 3), parseVoiceCommand("reduce the volume a lot"))
        assertEquals(VoiceCommand.Volume(true, 2), parseVoiceCommand("turn it up two steps"))
        assertEquals(VoiceCommand.SetVolume(40), parseVoiceCommand("set my volume to forty percent"))
        assertEquals(VoiceCommand.ChangeVolumePercent(-10), parseVoiceCommand("reduce the volume by ten percent"))
        assertEquals(VoiceCommand.SetVolume(30), parseVoiceCommand("volume 30%"))
        assertEquals(VoiceCommand.Unknown, parseVoiceCommand("set volume to 150 percent"))
        assertEquals(VoiceCommand.Volume(false), VoiceIntentModel.interpret("a little more", VoiceCommand.Volume(false)))
    }
}
