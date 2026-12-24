package com.allen.vybe

import com.allen.vybe.VoiceCommand.*

private val clockTime = Regex("""(\d{1,3}):([0-5]\d)""")
private val durationPart = Regex("""([a-z0-9 -]+?) *(hours?|hrs?|minutes?|mins?|seconds?|secs?|h|m|s)\b""")

internal fun durationSeconds(value: String): Int? {
    clockTime.matchEntire(value)?.let { return it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() }
    var rest = value.replace("half an hour", "30 minutes").replace("half a minute", "30 seconds")
        .replace("a minute and a half", "90 seconds").replace("a quarter of an hour", "15 minutes")
    var total = 0
    while (rest.isNotEmpty()) {
        val part = durationPart.matchAt(rest, 0) ?: return null
        val (amount, unit) = part.destructured
        val n = when (amount.trim()) {
            "a", "an" -> 1
            else -> voiceNumber(amount.trim())?.takeIf { it in 0..86400 } ?: return null
        }
        total += n * when (unit.first()) { 'h' -> 3600; 'm' -> 60; else -> 1 }
        if (total > 86400) return null
        rest = rest.substring(part.value.length).trimStart().removePrefix("and ")
    }
    return total
}

private val relative = Regex("""(?:(?:go|jump|move|skip|seek|wind) )?(fast forward|forward|forwards|ahead|rewind|back|backward|backwards|skip|jump|seek)(?: by)? (.+)""")
private val absolute = Regex("""(?:go|jump|skip|seek|fast forward|rewind) to (.+)""")
private val tracks = Regex("""(skip|skip ahead|skip back|go back|go forward|jump ahead|jump back) (?:the next )?(.+?) (?:songs?|tracks?)""")
private val timer = Regex("""(?:(?:set (?:a |the )?)?(?:sleep )?timer (?:for |to )?|(?:stop|pause)(?: playing| the music| music| playback)? (?:in|after) )(.+)""")

private fun movement(command: String): VoiceCommand? {
    tracks.matchEntire(command)?.let {
        val (direction, count) = it.destructured
        val n = voiceNumber(count)?.takeIf { it in 1..100 } ?: return null
        if (n == 1) return Transport(if ("back" in direction) "previous" else "next")
        return SkipTracks(if ("back" in direction) -n else n)
    }
    absolute.matchEntire(command)?.let {
        val seconds = durationSeconds(it.groupValues[1]) ?: return null
        return SeekTo(seconds * 1000L)
    }
    relative.matchEntire(command)?.let {
        val (direction, distance) = it.destructured
        val amount = distance.removeSuffix(" back").removeSuffix(" forward").removeSuffix(" ahead")
        val seconds = durationSeconds(amount) ?: voiceNumber(amount)?.takeIf { it in 1..3600 } ?: return null
        val backwards = direction.startsWith("back") || direction == "rewind" || distance.endsWith(" back")
        return SeekBy(seconds * if (backwards) -1000L else 1000L)
    }
    timer.matchEntire(command)?.let {
        val seconds = durationSeconds(it.groupValues[1]) ?: return null
        if (seconds >= 60 && seconds % 60 == 0) return Timer((seconds / 60).coerceAtMost(180))
    }
    return null
}

private val sourceRequest = Regex("""(play|shuffle|start) (?:(.*?) )?(?:from|in|off|on) (.+)""")
private val numbered = Regex("""(?:the )?(?:song|track)(?: number)? (.+)""")
private val ordinals = listOf("first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth", "ninth", "tenth")

private fun trackNumber(value: String): Int? {
    numbered.matchEntire(value)?.let { return voiceNumber(it.groupValues[1]) }
    val ordinal = Regex("""(?:the )?(\w+) (?:song|track)""").matchEntire(value) ?: return null
    return (ordinals.indexOf(ordinal.groupValues[1]) + 1).takeIf { it > 0 }
}

private fun scopedPlayback(command: String): VoiceCommand? {
    val (verb, selection, where) = sourceRequest.matchEntire(command)?.destructured ?: return null
    val source = where.removePrefix("my ").removePrefix("the ").removePrefix("a ")
    val query = when (selection) {
        "", "song", "track", "a song", "a track", "songs", "tracks", "music", "some music", "some songs", "something", "anything", "all songs" -> ""
        else -> selection.replace(Regex("""^(?:the |a )?(?:song|track) (?:called |named )?"""), "")
    }
    val shuffle = verb == "shuffle" || selection in setOf("something", "a song", "a track", "anything")
    val number = trackNumber(selection)
    if (source == "playlist" || source == "album")
        return Ask(if (source == "playlist") Source.PLAYLIST else Source.ALBUM, shuffle && query.isEmpty(), if (number == null) query else "", number)
    // Require a recognizable collection so titles like "Message in a Bottle" survive.
    val collection = collectionRequest("play " + source) as? VoiceCommand.Collection ?: return null
    return collection.copy(shuffle = (shuffle || collection.shuffle) && query.isEmpty(),
        song = if (number == null) query else "", number = number)
}

internal fun conversationalCommand(command: String): VoiceCommand? {
    when (command) {
        "louder", "turn it up", "turn up the music", "turn the music up", "volume up", "increase volume", "turn up the volume", "turn the volume up", "make it louder" -> return Volume(true)
        "quieter", "softer", "turn it down", "turn down the music", "turn the music down", "volume down", "decrease volume", "lower the volume", "turn down the volume", "turn the volume down", "make it quieter" -> return Volume(false)
        "enable autoplay", "autoplay on", "turn on autoplay", "turn autoplay on", "turn on auto play" -> return Autoplay(true)
        "disable autoplay", "autoplay off", "turn off autoplay", "turn autoplay off", "turn off auto play" -> return Autoplay(false)
        "what song", "what's this", "what song is it", "what song am i listening to", "what's the name of the song", "tell me the name of this song", "which song is playing", "which song is this" -> return Identify
        "play a song", "play song", "play a track", "play track", "play me a song" -> return Ask(null)
        "play playlist", "play a playlist", "play my playlist", "shuffle my playlist", "shuffle playlist" ->
            return Ask(Source.PLAYLIST, command.startsWith("shuffle"))
        "play an album", "play the album", "play album", "shuffle album" -> return Ask(Source.ALBUM, command.startsWith("shuffle"))
        "play artist", "play songs by", "play music by" -> return Ask(Source.ARTIST)
        "what's next", "what is next", "what's up next", "what song is up next", "what plays next", "what's the next track" -> return NextTitle
        "what was playing", "what was the last song", "what was that song", "what was the previous song" -> return Info.PREVIOUS
        "who is this by", "who's singing", "who is the artist", "who sings this song", "who is singing this song", "who's the artist" -> return Info.ARTIST
        "how much time is left", "how much longer", "how much time is left in this song", "how long is left", "time remaining", "how long until the next song" -> return Info.REMAINING
        "where am i in the song", "how far into the song am i", "how long is this song", "song progress" -> return Info.POSITION
        "how many songs are left", "how many songs are in the queue", "how many songs are queued", "queue status", "what's in my queue" -> return Info.QUEUE
        "how long until the music stops", "sleep timer status", "how much time is left on the timer", "how much time is left on my sleep timer" -> return Info.TIMER
        "is shuffle on", "is repeat on", "playback status" -> return Info.MODES
        "turn shuffle on", "shuffle the queue on" -> return Shuffle(true)
        "turn shuffle off", "stop shuffling" -> return Shuffle(false)
        "loop this", "repeat this", "repeat track", "put this song on repeat", "loop it" -> return Repeat(2)
        "turn repeat off", "stop looping", "don't repeat" -> return Repeat(0)
        "cancel the timer", "cancel my sleep timer", "cancel the sleep timer" -> return Timer(0)
        "save this", "like this track", "i love this", "favorite this song", "add this song to my liked songs" -> return Like(true)
        "unlike it", "unlike this track", "remove this song from my liked songs", "remove this from my favorites" -> return Like(false)
        "play it from the beginning", "play from the start", "go to the beginning", "start the song over", "restart it", "replay this song" -> return Transport("restart")
        "go back a bit", "back a little", "rewind a little" -> return SeekBy(-10000)
        "skip a bit", "skip ahead a little", "skip forward", "go forward" -> return SeekBy(10000)
        "show my playlists", "open my playlists", "open my library" -> return Open("library")
        "show my queue", "open my queue" -> return Open("queue")
    }
    if (Regex("""(?:what(?:'s| is)? (?:the )?(?:song|track|music)(?: name| title)?(?: is)?(?: currently)? (?:this|playing|on)|what(?:'s| is) (?:the name of )?(?:this|the current) (?:track|song)|what(?:'s| is) (?:currently )?playing|what song are you playing)(?: right now| now)?""").matches(command)) return Identify
    Regex("""(pause|stop|resume|unpause|continue|play) (?:playing )?(?:(?:the|this|my|current|the current) )?(?:song|track|music|playback|it)(?: now| right now)?""").matchEntire(command)?.let {
        return Transport(when (it.groupValues[1]) { "pause" -> "pause"; "stop" -> "stop"; else -> "play" })
    }
    if (Regex("""(?:skip|change|switch)(?: (?:this|the|current|the current))? (?:song|track)|(?:(?:go|skip|jump|switch|move) to |play )?(?:the )?next(?: song| track)?""").matches(command)) return Transport("next")
    if (Regex("""(?:(?:go|skip|jump) (?:back )?to |play )?(?:the )?previous(?: song| track)?""").matches(command)) return Transport("previous")
    movement(command)?.let { return it }
    if (command.startsWith("skip to the "))
        trackNumber(command.removePrefix("skip to "))?.let { return Select(it) }
    if (command.startsWith("queue up ")) return QueueSong(command.removePrefix("queue up "), false)
    if (command.startsWith("add to my queue ")) return QueueSong(command.removePrefix("add to my queue "), false)
    scopedPlayback(command)?.let { return it }
    if (command.startsWith("skip ") || command.startsWith("seek ") || command.startsWith("rewind ") ||
        command.startsWith("set a sleep timer ") || command.startsWith("sleep timer for ")) {
        VoiceIntentModel.interpret(command)?.let { return it }
        val explicitTarget = Regex("""(?:skip|seek|rewind) (?:to |by )?(?:[0-9]+|one|two|three|four|five|ten|twenty|thirty|a song|the song|a track|the track|the next|next)\b""").matches(command)
        if (explicitTarget || command.startsWith("seek ") || command.startsWith("rewind ")) return Clarify
    }
    if (command.startsWith("play ")) trackNumber(command.removePrefix("play "))?.let { return Select(it) }
    return null
}

internal fun spokenTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return listOf(seconds / 3600 to "hour", seconds / 60 % 60 to "minute", seconds % 60 to "second")
        .filter { it.first > 0 }.joinToString(" ") { (n, unit) -> "$n $unit" + if (n == 1L) "" else "s" }
        .ifEmpty { "0 seconds" }
}
