package com.allen.vybe

import org.junit.Assert.*
import org.junit.Test

class VoicePlannerRegressionTest {
    @Test fun twoHundredAndFortySongUtterancesKeepTheirEntity() {
        val songs = listOf("Bailamos", "Gulabi Aankhen", "Blue Monday", "Turn It Down", "Something",
            "Believe It", "Believer", "Shape of You", "Despacito", "Tum Hi Ho", "Naatu Naatu",
            "Jimikki Kammal", "Gangnam Style", "Gasolina", "Baila Baila", "Somebody That I Used to Know",
            "Kanneer Poovinte", "Mundhinam Parthene", "Kal Ho Naa Ho", "Chaand Baaliyan")
        val forms = listOf(
            "play %s", "please play %s", "can you play %s", "could you play %s", "put %s on",
            "let's listen to %s", "i wanna listen to %s", "i feel like listening to %s",
            "get me %s", "start playing %s", "play %s for me", "can i hear %s"
        )
        var checked = 0
        for (song in songs) for (form in forms) {
            val phrase = form.replace("%s",song)
            val result = parseVoiceCommand(phrase)
            assertEquals("$phrase => $result",VoiceCommand.PlaySong(song),result)
            checked++
        }
        assertTrue(checked >= 200)
    }

    @Test fun mixedLanguageMusicCommands() {
        val cases = listOf(
            "Arijit Singh ka koi gaana chalao" to VoiceCommand.Collection(VoiceCommand.Source.ARTIST,"Arijit Singh"),
            "Hindi gaane chalao" to VoiceCommand.Discover("hindi songs"),
            "play some Malayalam songs" to VoiceCommand.Discover("malayalam songs"),
            "volume thoda kam kar" to VoiceCommand.Volume(false),
            "agla gaana lagao" to VoiceCommand.Transport("next"),
            "ye gaana dobara chala" to VoiceCommand.Transport("restart"),
            "play something by Imagine Dragons" to VoiceCommand.Collection(VoiceCommand.Source.ARTIST,"Imagine Dragons"),
            "play the song which goes first things first" to VoiceCommand.Discover("first things first",lyric=true)
        )
        cases.forEach { (phrase,expected) -> assertEquals(phrase,expected,parseVoiceCommand(phrase)) }
    }

    @Test fun plansRespectOrderAndNegation() {
        assertEquals(VoiceCommand.Plan(listOf(VoiceCommand.PlaySong("Believer"),VoiceCommand.Volume(false,1))),
            parseVoiceCommand("play Believer and turn the volume down"))
        assertEquals(VoiceCommand.Plan(listOf(VoiceCommand.PlaySong("Believer"),VoiceCommand.PlaySong("Thunder"))),
            parseVoiceCommand("play Believer then Thunder"))
        assertEquals(VoiceCommand.PlaySong("Demons"),parseVoiceCommand("don't play Believer, play Demons"))
        assertEquals(VoiceCommand.Unknown,parseVoiceCommand("don't play Believer"))
        assertEquals(VoiceCommand.Correction("Bailamos"),parseVoiceCommand("No, I meant Bailamos"))
        assertEquals(VoiceCommand.Local.CLEAR_QUEUE,parseVoiceCommand("clear the queue"))
        assertEquals(VoiceCommand.StopAfter(3),parseVoiceCommand("stop after three songs"))
        assertEquals(VoiceCommand.FromEnd(30000),parseVoiceCommand("play the last thirty seconds"))
        assertEquals(VoiceCommand.SeekTo(90000),parseVoiceCommand("play from one minute and thirty seconds"))
        assertEquals(VoiceCommand.PlaylistEdit("Road Trip",VoiceCommand.Edit.CREATE),
            parseVoiceCommand("create a playlist called Road Trip"))
    }

    @Test fun idleSpeechDoesNotBecomeACommand() {
        val negatives = listOf("blue sky", "the song was loud", "maybe a little later", "I have to go",
            "playful conversation", "never play that", "I don't know", "turn the page", "I am feeling happy",
            "music is playing on the radio", "how are you", "hello there", "have a nice day",
            "increase your chances", "lower the window", "skip lunch", "pause for thought",
            "volume of water", "I said something", "thank you", "maybe play later", "tomorrow morning",
            "go to the store", "we can resume later", "cancel the meeting", "it was a nice song")
        negatives.forEach { assertEquals(it,VoiceCommand.Unknown,parseVoiceCommand(it)) }
    }
}
