package com.allen.vybe

import com.allen.vybe.domain.Track
import org.junit.Assert.*
import org.junit.Test

class VoiceSongTest {
    private fun song(title: String, artist: String = "Artist") = Track(
        java.util.UUID.nameUUIDFromBytes(title.toByteArray()).toString().replace("-", "").take(11), title, artist
    )

    @Test fun commandIsRemovedOnceEvenWhenBothDecodersHearBlue() {
        val repaired = playbackSpeech("hey music blue Bailamos", listOf("blue Bailamos"))
        assertEquals(VoiceCommand.PlaySong("Bailamos"), parseVoiceCommand(repaired))
        assertEquals(VoiceCommand.PlaySong("Bailamos"), mediaPlayRequest("blue Bailamos"))
        assertEquals(VoiceCommand.PlaySong("Bailamos"), parseVoiceCommand("please play, play Bailamos"))
        assertEquals(VoiceCommand.PlaySong("Blue Monday"), parseVoiceCommand("play Blue Monday"))
        assertEquals(VoiceCommand.PlaySong("Play That Funky Music"), parseVoiceCommand("play the song called Play That Funky Music"))
    }

    @Test fun recognizesTransliterationsAndBoundaries() {
        val original = song("Gulabi Aankhen | Original Song")
        assertEquals(original, matchSong("Gulaabi Aankhen", listOf(original)))
        assertEquals(original, matchSong("\u0917\u0941\u0932\u093e\u092c\u0940 \u0906\u0902\u0916\u0947\u0902", listOf(original)))
        assertEquals("Bailamos", spokenSongTitle("by lamos"))
        assertEquals("Bailamos", spokenSongTitle("baila mos"))
        assertEquals(song("Coraz\u00f3n"), matchSong("corazon", listOf(song("Coraz\u00f3n"))))
    }

    @Test fun rejectsWeakOrUnrelatedUploadsAndRespectsArtist() {
        val original = song("Enrique Iglesias - Bailamos (Official Music Video)", "EnriqueIglesiasVEVO")
        val others = listOf(song("Bailamos Reaction"), song("Bailamos (cover)"), song("Bailamos Tutorial"), song("Other"))
        assertNull(matchSong("Bailamos", others))
        val ranked = rankSongs(listOf("Bailamos by Enrique Iglesias"), others + original)
        assertEquals(ranked.toString(), original, decisive(ranked))
        assertNull(matchSong("Bailamos by someone else", listOf(original)))
        assertNull(matchSong("Hello", listOf(song("Hello World"))))
        assertEquals(song("Bailamos Remix"), matchSong("Bailamos remix", listOf(song("Bailamos Remix"))))
    }
}
