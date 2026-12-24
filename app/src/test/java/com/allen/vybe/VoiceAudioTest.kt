package com.allen.vybe

import com.allen.vybe.domain.Track
import org.junit.Assert.*
import org.junit.Test

class VoiceAudioTest {
    @Test fun keepsOnlyLastUtterance() {
        val window = VoiceAudio(5)
        window.add(shortArrayOf(1,2,3), 3)
        window.add(shortArrayOf(4,5,6), 3)
        assertArrayEquals(shortArrayOf(2,3,4,5,6), window.take())
        assertTrue(window.take().isEmpty())
    }

    @Test fun secondPassCanRepairTitlesButCannotInventCommands() {
        assertEquals("play Bailamos", chooseTitle("play by the amonst", "Hey Music, play Bailamos."))
        assertEquals("play Believer", chooseTitle("play Believer", "stop"))
        assertEquals("hello world", chooseTitle("hello world", "play Believer"))
        assertEquals("Bailamos", spokenSongTitle("by the amonst"))
        assertEquals(VoiceCommand.Correction("Bailamos"), parseVoiceCommand("No, I meant Bailamos"))
        val original = "play believer by imagine dragons"
        val other = "Hey music! Play Believe or Buy Imagine Dragons!"
        assertEquals(original, chooseTitle(original, other))
        assertNotNull(alternateTitle(original, original, other))
        assertNull(alternateTitle(original, original, "stop"))
        assertFalse(needsWhisper("lower the volume"))
        assertTrue(needsWhisper("play Bailamos"))
    }

    @Test fun phoneticMatchesRejectAmbiguity() {
        val track = Track("abcdefghijk","Believer","Imagine Dragons")
        assertEquals(track, matchSong("Beliver", listOf(track)))
        assertNull(matchSong("Beliver", listOf(track,track.copy(id="bcdefghijkl"))))
    }
}
