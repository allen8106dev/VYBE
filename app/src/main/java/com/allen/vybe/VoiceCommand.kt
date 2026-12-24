package com.allen.vybe

sealed interface VoiceCommand {
    data class Transport(val action: String): VoiceCommand
    data class Shuffle(val enabled: Boolean?): VoiceCommand
    data class Repeat(val mode: Int): VoiceCommand
    data class SeekBy(val milliseconds: Long): VoiceCommand
    data class Autoplay(val enabled: Boolean): VoiceCommand
    data class Volume(val raise: Boolean, val steps: Int = 1): VoiceCommand
    data class ChangeVolumePercent(val delta: Int): VoiceCommand
    data class SetVolume(val percent: Int): VoiceCommand
    data class Plan(val actions: List<VoiceCommand>): VoiceCommand
    data class Discover(val terms: String, val artist: String = "", val exclude: String = "", val enqueue: Int = 0, val lyric: Boolean = false): VoiceCommand
    data class PlaylistEdit(val name: String, val operation: Edit): VoiceCommand
    enum class Edit { CREATE, ADD, REMOVE }
    enum class Local : VoiceCommand {
        MUTE, UNMUTE, CLEAR_QUEUE, REMOVE_NEXT, QUEUE_THIS, TOP, DOWNLOAD, MIDDLE,
        MOST_PLAYED, YESTERDAY, PLAYLIST_INFO, ALBUM_INFO, PREVIOUS, HAPPIER, RETRY, RECENT
    }
    data class FromEnd(val ms: Long): VoiceCommand
    data class StopAfter(val songs: Int): VoiceCommand
    data class Version(val kind: String): VoiceCommand
    data object Unknown: VoiceCommand
    data class SeekTo(val milliseconds: Long): VoiceCommand
    data class SkipTracks(val delta: Int): VoiceCommand
    enum class Info : VoiceCommand { REMAINING, POSITION, QUEUE, TIMER, PREVIOUS, ARTIST, MODES }
    data class Ask(val source: Source?, val shuffle: Boolean = false, val song: String = "", val number: Int? = null): VoiceCommand
    data class Timer(val minutes: Int): VoiceCommand
    data class Open(val screen: String): VoiceCommand
    data class Correction(val title: String): VoiceCommand
    data class PlaySong(val query: String): VoiceCommand
    data class Search(val query: String): VoiceCommand
    data class Like(val enabled: Boolean): VoiceCommand
    enum class Source { LIKES, DOWNLOADS, RECENT, PLAYLIST, ALBUM, ARTIST, SIMILAR }
    data class Collection(val source: Source, val name: String = "", val shuffle: Boolean = false,
        val song: String = "", val number: Int? = null): VoiceCommand
    data class QueueSong(val query: String, val next: Boolean): VoiceCommand
    data class Select(val number: Int): VoiceCommand
    data object Clarify: VoiceCommand
    data object NextTitle: VoiceCommand
    data object Identify: VoiceCommand
    data object Cancel: VoiceCommand
    data object Help: VoiceCommand
    data object DisableWake: VoiceCommand
}

// Resolve the verb only at the start of a spoken request. Never rewrite the
// title after an explicit verb ("play Blue Monday") or a typed search.
private val spokenPrefix = Regex(
    """(?i)^((?:(?:(?:hey|okay|ok) music|hey riff ?plum|please|can you|could you|would you|will you|can we|would you mind|i want you to|i'd like you to)[, ]+)*)(play|blue|blew)[, :]+(.+)$"""
)

internal fun playbackSpeech(raw: String, alternatives: List<String> = emptyList()): String {
    val text = raw.trim().replace(Regex("""\s+"""), " ")
    val match = spokenPrefix.matchEntire(text) ?: return text
    val (prefix, verb, title) = match.destructured
    if (verb.equals("play", true)) return prefix + "play " + title
    // Two decoders can make the same play/blue mistake. A repeated
    // "blue" hypothesis is not evidence that it belongs to the title.
    val explicit = alternatives.firstOrNull { alternative ->
        val alt = spokenPrefix.matchEntire(alternative.trim())
        alt != null && alt.groupValues[2].equals("play", true) &&
            alt.groupValues[3].equals("blue $title", true)
    }
    if (explicit != null) return prefix + "play Blue " + title
    return prefix + "play " + title
}

// A constrained decoder can hallucinate a command from ordinary speech.
// Use it only to repair a similar first word with an explicit matching verb.
private val heardVerb = Regex("""(?i)^((?:(?:hey music|okay music|ok music|please|can you|could you|would you)[, ]+)*)([a-z]+)(.*)$""")
private val confusions = mapOf(
    "play" to setOf("blue", "blew", "pray", "clay", "plate", "plae", "pay", "lay"),
    "pause" to setOf("paws", "pose", "pors", "cause", "pours"),
    "skip" to setOf("ship", "skit"),
    "lower" to setOf("low", "slower", "loer"),
    "raise" to setOf("rays", "race"),
    "reduce" to setOf("juice", "reduced"),
    "resume" to setOf("resoom", "resumed")
)

internal fun recognizedSpeech(raw: String, alternatives: List<String>): String {
    val text = raw.trim().replace(Regex("""\s+"""), " ")
    val (prefix, word, rest) = heardVerb.matchEntire(text)?.destructured ?: return text
    val verb = confusions.entries.firstOrNull { word.lowercase() in it.value }?.key ?: return text
    val agreement = alternatives.any { other ->
        val alt = heardVerb.matchEntire(other.trim()) ?: return@any false
        alt.groupValues[2].equals(verb, true) &&
            (alt.groupValues[3].trim() == "[unk]" || alt.groupValues[3].trim().equals(rest.trim(), true))
    }
    if (!agreement) return text
    return prefix + verb + rest
}

internal fun mediaPlayRequest(raw: String): VoiceCommand {
    val query = raw.trim()
    // MediaSession callers often send only the title, with no spoken command.
    val spoken = when {
        spokenPrefix.matches(query) -> playbackSpeech(query)
        query.equals("play", true) -> "play"
        else -> "play $query"
    }
    return parseVoiceCommand(spoken)
}

/** Bare names are allowed only in an explicit title field or a pending answer. */
fun parseVoiceCommand(spoken: String, allowTitle: Boolean = false): VoiceCommand =
    VoicePlanner.parse(spoken, allowTitle)

internal fun parseSingle(spoken: String, allowTitle: Boolean = false): VoiceCommand {
    val text = spoken.trim().take(200).replace('\u2019', '\'').replace(Regex("""\s+"""), " ").replace(Regex("[.!?]+$"), "").trim()
        .replace(Regex("""(?i)^(?:(?:hey music|okay music|ok music|hey riff ?plum|please|can you|could you|would you|will you|can we|would you mind|i want you to|i'd like you to)[, ]+)+"""), "")
        .replace(Regex("""(?i)^(?:play[, :]+)+(?=\S)"""), "play ")
        .replace(Regex("""(?i)(?:,? (?:please|for me|on riff ?plum))+$"""), "").trim()
        .replace(Regex("""(?i)^(?:would you mind |do you mind )?playing\s+"""), "play ")
        .replace(Regex("""(?i)^(?:put on|start playing|could i hear|let me listen to|i want to play|i wanna play|i want to (?:hear|listen to)|i'd like to (?:hear|listen to)|let's listen to|listen to|gimme|play me|let me hear|i feel like listening to|i wanna hear|i wanna listen to|play)\s+(?=\S)"""), "play ")
    Regex("""(?i)play (?:the |a )?(?:song|track) (.+)""").matchEntire(text)?.let {
        val title = it.groupValues[1]
        if (title.startsWith("called ", true) || title.startsWith("named ", true)) {
            if (!title.contains(" from ", true)) return VoiceCommand.PlaySong(title.substringAfter(" "))
        }
        if (voiceNumber(title.lowercase().removePrefix("number ")) == null &&
            !title.contains(" from ", true) && !title.startsWith("from ", true) && !title.endsWith(" next", true))
            return VoiceCommand.PlaySong(title)
    }
    val command=text.lowercase(java.util.Locale.ROOT).replace(Regex("\\s+")," ")
        .removePrefix("please ").removeSuffix(" please")
    Regex("""(?i)(?:no[, ]+)?i meant (?:play )?(.+)""").matchEntire(text)?.let {
        return VoiceCommand.Correction(it.groupValues[1])
    }
    if (command == "skip it" || command == "skip this") return VoiceCommand.Transport("next")
    if (command.startsWith("skip to track ") || command.startsWith("skip to song ")) {
        voiceNumber(command.substringAfter("skip to ").substringAfter(" ").removePrefix("number "))?.let {
            return VoiceCommand.Select(it)
        }
    }
    conversationalCommand(command)?.let { return it }
    val transport=when(command){
        "hold on","pause it","pause this","pause","pause music","pause the music","pause playback" -> "pause"
        "play","resume","keep playing","resume the music","resume music","resume playback","continue","continue playing","play music","play the music" -> "play"
        "stop","stop music","stop the music","stop playback" -> "stop"
        "skip it","skip this","play the next song","play next","play the next track","next","skip","skip song","skip this song","next song","next track","skip to next song" -> "next"
        "play the previous song","go back one song","previous","previous song","previous track","go back","last song" -> "previous"
        "restart","replay","restart song","restart this song","start over" -> "restart"
        else -> null
    }
    if(transport!=null)return VoiceCommand.Transport(transport)
    collectionRequest(command)?.let { return it }
    return when(command){
        "cancel", "never mind", "nevermind", "forget it", "cancel that" -> VoiceCommand.Cancel
        "what song is next", "what's playing next", "what is playing next", "what is the next song", "what's the next song" -> VoiceCommand.NextTitle
        "what is playing", "what's playing", "what song is this", "what is this song", "what's this song", "who sings this", "who is singing", "name this song", "what am i listening to" -> VoiceCommand.Identify
        "i like this", "i love this song", "like it", "save it", "add this to my liked songs", "add this to my favorites" -> VoiceCommand.Like(true)
        "skip this track", "change the song", "another song", "play something else", "skip to the next song" -> VoiceCommand.Transport("next")
        "play that again", "play it again", "from the beginning", "restart this track" -> VoiceCommand.Transport("restart")
        "pause for a second", "pause this song", "pause the song" -> VoiceCommand.Transport("pause")
        "carry on", "continue the music", "unpause", "resume the song" -> VoiceCommand.Transport("play")
        "stop playing", "stop the song" -> VoiceCommand.Transport("stop")
        "stop after half an hour", "sleep timer for half an hour", "stop in half an hour" -> VoiceCommand.Timer(30)
        "stop in an hour", "sleep timer for an hour", "stop after an hour" -> VoiceCommand.Timer(60)
        "rewind", "rewind a bit" -> VoiceCommand.SeekBy(-10000)
        "fast forward", "skip ahead" -> VoiceCommand.SeekBy(10000)
        "shuffle all","shuffle","shuffle music","shuffle the queue" -> VoiceCommand.Shuffle(null)
        "shuffle on","enable shuffle","turn on shuffle" -> VoiceCommand.Shuffle(true)
        "shuffle off","disable shuffle","turn off shuffle" -> VoiceCommand.Shuffle(false)
        "repeat","repeat all","repeat queue","repeat the queue","repeat on" -> VoiceCommand.Repeat(1)
        "repeat one","repeat song","repeat this song","loop this song","loop song" -> VoiceCommand.Repeat(2)
        "repeat off","turn off repeat","disable repeat","stop repeating" -> VoiceCommand.Repeat(0)
        "cancel timer","cancel sleep timer","turn off sleep timer","sleep timer off" -> VoiceCommand.Timer(0)
        "home","go home","open home","homepage","go to homepage","go to home" -> VoiceCommand.Open("home")
        "open search","search music","find music" -> VoiceCommand.Open("search")
        "open library","my library","your library","show library" -> VoiceCommand.Open("library")
        "downloads","open downloads","my downloads","offline music" -> VoiceCommand.Open("downloads")
        "liked songs","open liked songs","my liked songs","favorites","favourites" -> VoiceCommand.Open("liked")
        "queue","open queue","show queue","up next" -> VoiceCommand.Open("queue")
        "open player","now playing","show player" -> VoiceCommand.Open("browser-player")
        "open settings","settings" -> VoiceCommand.Open("settings")
        "help","voice help","what can you do" -> VoiceCommand.Help
        "like this song","like song","save this song","add to liked songs","like this" -> VoiceCommand.Like(true)
        "unlike this song","unlike song","remove from liked songs","unlike this" -> VoiceCommand.Like(false)
        "stop listening","turn off voice assistant","turn off wake word" -> VoiceCommand.DisableWake
        else -> {
            val position = Regex("""(?:play|go to|skip to) (?:song|track)(?: number)? (.+)""").matchEntire(command)
                ?.let { voiceNumber(it.groupValues[1]) }
            val queued = Regex("""(?:add |queue |play )(.*?)( to (?:the |my )?queue| next)?""").matchEntire(command)
            when {
                position != null -> VoiceCommand.Select(position)
                queued != null && queued.groupValues[1].isNotBlank() &&
                    (command.startsWith("queue ") ||
                        command.startsWith("add ") && queued.groupValues[2].isNotBlank() ||
                        command.startsWith("play ") && queued.groupValues[2] == " next") ->
                    VoiceCommand.QueueSong(queued.groupValues[1], queued.groupValues[2] == " next")
                command.startsWith("search for ") -> VoiceCommand.Search(text.substringAfter(" ").substringAfter(" ").trim())
                command.startsWith("find ")||command.startsWith("search ") -> VoiceCommand.Search(text.substringAfter(" ").trim())
                command.startsWith("play ") -> VoiceCommand.PlaySong(text.substringAfter(" ").trim())
                command.startsWith("listen to ") -> VoiceCommand.PlaySong(text.substringAfter(" ").substringAfter(" ").trim())
                else -> VoiceIntentModel.interpret(command)
                    ?: if (allowTitle && text.isNotBlank()) VoiceCommand.PlaySong(text) else VoiceCommand.Unknown
            }
        }
    }
}

internal fun voiceNumber(text: String): Int? {
    text.toIntOrNull()?.let{return it}
    val values=mapOf("one" to 1,"two" to 2,"three" to 3,"four" to 4,"five" to 5,"six" to 6,"seven" to 7,"eight" to 8,"nine" to 9,"ten" to 10,"eleven" to 11,"twelve" to 12,"thirteen" to 13,"fourteen" to 14,"fifteen" to 15,"sixteen" to 16,"seventeen" to 17,"eighteen" to 18,"nineteen" to 19,"twenty" to 20,"thirty" to 30,"forty" to 40,"fifty" to 50,"sixty" to 60,"seventy" to 70,"eighty" to 80,"ninety" to 90)
    var result=0
    for(word in text.replace('-',' ').split(' ')){if(word=="and")continue;if(word=="hundred"){result=result.coerceAtLeast(1)*100}else result+=values[word]?:return null}
    return result.takeIf{it>0}
}

internal fun collectionRequest(command: String): VoiceCommand? {
    if (command in setOf("play more like this", "more like this", "play similar songs", "play something similar"))
        return VoiceCommand.Collection(VoiceCommand.Source.SIMILAR)
    if (command in setOf("play more by this artist", "play more from this artist", "play more by them", "play something else by him", "play something else by her", "play something else by them", "more by this artist", "play this artist", "play more of this artist"))
        return VoiceCommand.Collection(VoiceCommand.Source.ARTIST)
    val prefix = Regex("""^(play|shuffle|mix up|start|listen to) (.+)$""").matchEntire(command) ?: return null
    val body = prefix.groupValues[2]
    val shuffle = prefix.groupValues[1] in setOf("shuffle", "mix up") ||
        body.endsWith(" on shuffle") || body.endsWith(" in shuffle mode") || body.startsWith("shuffle ")
    val target = body.removeSuffix(" on shuffle").removeSuffix(" in shuffle mode").removePrefix("shuffle ")
        .replace(Regex("""^(?:songs from |music from |tracks from |all (?:of )?)?(?:my |the |a )?"""), "")
    val source = when (target.removeSuffix(" playlist")) {
        "liked songs", "liked tracks", "likes", "favorites", "favourites", "favorite songs",
        "favourite songs", "songs i like", "songs i liked", "liked music", "like songs", "songs i love", "liked", "favourites mix" -> VoiceCommand.Source.LIKES
        "downloads", "downloaded songs", "downloaded music", "offline music", "offline songs",
        "local songs", "music offline", "saved downloads" -> VoiceCommand.Source.DOWNLOADS
        "recent songs", "recently played", "recently played songs", "listening history", "recent plays" -> VoiceCommand.Source.RECENT
        else -> null
    }
    if (source != null) return VoiceCommand.Collection(source, shuffle = shuffle)
    val byArtist = Regex("""^(.+?) album by (.+)$""").matchEntire(target)
    if (byArtist != null) return VoiceCommand.Collection(VoiceCommand.Source.ALBUM,
        byArtist.groupValues[1] + " by " + byArtist.groupValues[2], shuffle)
    val named = Regex("""^(album|playlist|artist|songs by|music by|something by|some music by|tracks by|some songs by) (?:called |named )?(.+)$""").matchEntire(target)
    if (named != null) {
        val kind = when (named.groupValues[1]) {
            "album" -> VoiceCommand.Source.ALBUM
            "playlist" -> VoiceCommand.Source.PLAYLIST
            else -> VoiceCommand.Source.ARTIST
        }
        return VoiceCommand.Collection(kind, named.groupValues[2], shuffle)
    }
    for ((suffix, kind) in listOf(" playlist" to VoiceCommand.Source.PLAYLIST, " album" to VoiceCommand.Source.ALBUM)) {
        if (target.endsWith(suffix)) return VoiceCommand.Collection(kind, target.removeSuffix(suffix), shuffle)
    }
    if (shuffle && target !in setOf("on", "off", "music", "queue", "all", "the queue"))
        return VoiceCommand.Collection(VoiceCommand.Source.PLAYLIST, target, true)
    return null
}
