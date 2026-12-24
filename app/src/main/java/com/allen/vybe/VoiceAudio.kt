package com.allen.vybe

/** Retain at most one utterance in memory, including the onset before wake confirmation. */
internal class VoiceAudio(private val capacity: Int = 16000 * 13) {
    private val samples = ShortArray(capacity)
    private var cursor = 0
    private var used = 0
    private var voiced = 0
    val hasSpeech get() = voiced >= 3200
    fun add(chunk: ShortArray, n: Int) {
        var power = 0L
        for (i in 0 until n) power += chunk[i].toLong() * chunk[i]
        if (power > 250L * 250L * n) voiced += n
        val first = minOf(n, capacity - cursor)
        chunk.copyInto(samples, cursor, 0, first)
        if (first < n) chunk.copyInto(samples, 0, first, n)
        cursor = (cursor + n) % capacity
        used = minOf(capacity, used + n)
    }
    fun take(): ShortArray {
        val out = ShortArray(used)
        val start = (cursor - used + capacity) % capacity
        val first = minOf(used, capacity - start)
        samples.copyInto(out, 0, start, start + first)
        if (first < used) samples.copyInto(out, first, 0, used - first)
        clear()
        return out
    }
    fun clear() { samples.fill(0, 0, used); used = 0; cursor = 0; voiced = 0 }
}

private val wakeText = Regex("""(?i)^(?:(?:hey|okay|ok)[ ,]+music[ ,.!?]*)""")
private val noise = Regex("""(?i)(?:\[.*]|\(.*\)|thank you(?: for watching)?|thanks for watching|subscribe|music|[. ?]+)""")

internal fun needsWhisper(command: String): Boolean = when (val request = parseVoiceCommand(command)) {
    is VoiceCommand.Correction, is VoiceCommand.PlaySong, is VoiceCommand.Search, is VoiceCommand.QueueSong, VoiceCommand.Unknown -> true
    is VoiceCommand.Collection -> request.name.isNotEmpty()
    else -> false
}

// The second pass can supply a better title, never a new control or a guessed wake phrase.
internal fun chooseTitle(command: String, transcript: String?, answer: Boolean = false): String {
    val clean = transcript?.replace(wakeText, "")?.trim(' ', '.', '!', '?', ',', '"', '\u201c', '\u201d').orEmpty()
    if (clean.isBlank() || noise.matches(clean)) return command
    val first = parseVoiceCommand(command)
    val second = parseVoiceCommand(clean)
    if (first is VoiceCommand.PlaySong && second is VoiceCommand.PlaySong &&
        first.query.contains(" by ", true) && !second.query.contains(" by ", true)) return command
    if (first == VoiceCommand.Unknown && answer && second == VoiceCommand.Unknown) return clean
    if (first is VoiceCommand.PlaySong && second == VoiceCommand.Unknown &&
        clean.any { it.code > 0x02ff && it.isLetter() } && !clean.contains("play ", true))
        return "play the song called $clean"
    val compatible = when (first) {
        is VoiceCommand.Correction -> second is VoiceCommand.Correction
        is VoiceCommand.PlaySong -> second is VoiceCommand.PlaySong
        is VoiceCommand.QueueSong -> second is VoiceCommand.QueueSong && first.next == second.next
        is VoiceCommand.Search -> second is VoiceCommand.Search
        is VoiceCommand.Collection -> second is VoiceCommand.Collection && first.source == second.source &&
            first.shuffle == second.shuffle && first.number == second.number && first.song.isEmpty() == second.song.isEmpty()
        VoiceCommand.Unknown -> second is VoiceCommand.PlaySong &&
            command.substringBefore(' ').lowercase() in setOf("play", "clay", "pray", "blue", "blew", "pay", "lay", "plate")
        else -> false
    }
    return if (compatible) clean else command
}

// Only pass alternate *song titles* to the resolver. Never run a second action.
internal fun alternateTitle(primary: String, original: String, whisper: String?): String? {
    val title = (parseVoiceCommand(primary) as? VoiceCommand.PlaySong)?.query ?: return null
    return listOfNotNull(original, whisper?.replace(wakeText, "")).mapNotNull {
        (parseVoiceCommand(it) as? VoiceCommand.PlaySong)?.query
    }.firstOrNull { !it.equals(title, true) && !noise.matches(it) }
}
