package com.allen.vybe

import com.allen.vybe.VoiceCommand.*

/** Only allowlisted actions leave this parser. Split on boundaries with an actionable tail. */
internal object VoicePlanner {
    private val leading = Regex("""(?i)^(?:(?:hey music|ok music|okay music|hey riff ?plum|um+|uh+|please|actually|bro|yaar|you know|can you|could you|would you|would you please)[, ]+)+""")
    private val rethink = Regex("""(?i)(?:[, ]+)(?:actually(?: no)?|no[, ]+instead|scratch that|i mean|no)[, ]+(?=(?:play|pause|skip|stop|put on|turn|resume|shuffle|cancel)\b)""")
    private val join = Regex("""(?i)(?:,\s*|\s+)(?:and then|then|and)(?:,\s*|\s+)""")
    private val negative = Regex("""(?i)^(?:do not|don't|dont|never|don't ever|not now)\b""")
    private val language = "hindi|english|malayalam|tamil|telugu|punjabi|marathi|bengali|kannada|urdu|gujarati|spanish|portuguese|french|japanese|korean|arabic|russian|german|italian|indian"
    private val style = "sad|romantic|chill|relaxing|relaxed|upbeat|happy|calm|workout|party|dance|jazz|rock|pop|hip hop|rap|classical|lofi|lo fi|bollywood|indie|country|metal|blues|focus|sleep|devotional|retro|acoustic|[0-9]{2,4}s|nineties|eighties"
    private val discovery = Regex("""(?:play|shuffle) (?:some |kuch |something |a bit of )?(?:some )?((?:(?:$language|$style) ?){1,3})(?: songs?| tracks?| music| gaane| for (?:a )?(?:long )?(?:drive|run|workout|study|sleep))?""")
    private val versions = "original|acoustic|live|studio|instrumental|remix|karaoke|unplugged|slowed|sped up|cover"
    private val explicitVersion = Regex("""play (?:the )?($versions)(?: version| recording| mix)? (?:of )?(.+)""")
    private val controlWords = Regex("""(?:and|then|please|music|it|that|something|whatever|hello|hi|thanks|thank you|nothing|yes|no|i don't know|what|good morning|how are you|okay|you|me|cancel|never mind)""")

    fun parse(raw: String, allowTitle: Boolean = false): VoiceCommand {
        var phrase = raw.take(240).trim().replace('\u2019','\'').replace(Regex("""\s+""")," ")
            .trimEnd('.', '!', '?').replace(leading,"").trim()
        if (phrase.isBlank()) return Unknown
        if (phrase.startsWith("play the song called ",true) || phrase.startsWith("play song named ",true))
            return parseSingle(phrase)
        rethink.findAll(phrase).lastOrNull()?.let { phrase = phrase.substring(it.range.last + 1) }
        if (negative.containsMatchIn(phrase)) {
            val replacement = Regex("""(?i)^(?:don't|do not|dont) play .+?[, ]+(?:instead )?play (.+)""").matchEntire(phrase)
            return if (replacement != null) single("play " + replacement.groupValues[1], false) else Unknown
        }
        if (phrase.endsWith(" instead",true)) phrase = phrase.dropLast(8)
        val parts = join.split(phrase)
        if (parts.size in 2..5 && !phrase.contains(" minute and ",true) && !phrase.contains(" minutes and ",true)) {
            val first = single(parts.first(),false)
            val sequence = join.findAll(phrase).toList()
            val actions = mutableListOf(first)
            for (i in 1 until parts.size) {
                val part = parts[i].trim()
                val tail = single(part,false)
                if (tail == Unknown && sequence[i-1].value.contains("then",true) && first is PlaySong)
                    actions += PlaySong(part.removePrefix("play "))
                else actions += tail
            }
            if ((actions.all { it != Unknown && it != Clarify && it !is Ask } &&
                actions.drop(1).none { it is PlaySong }) || actions.all { it is PlaySong } ||
                (first == Local.QUEUE_THIS && actions.size == 2 && actions.last() is PlaySong))
                return Plan(actions)
            if (sequence.any { it.value.contains("then", true) }) return Clarify
        }
        return single(phrase, allowTitle)
    }

    private fun single(phrase: String, allowTitle: Boolean): VoiceCommand {
        val c = phrase.lowercase().removeSuffix(" please").removeSuffix(" yaar").trim()
        when (c) {
            "wait","hang on","one second","pause that","pause for now","ruk ja","gaana roko","gana roko","pause kar" -> return Transport("pause")
            "go on","start again from where we stopped","chalu karo","resume kar","play kar" -> return Transport("play")
            "shut the music off","turn off the music","enough music","music band karo" -> return Transport("stop")
            "something else","i don't like this one","play another one","agla gaana","agla gana","agla gaana lagao","agla gana lagao","next wala play kar","agla gaana chalao","next kar" -> return Transport("next")
            "go back to the song before this","the previous one","play the song before this","pichla gaana" -> return Local.PREVIOUS
            "play this again","repeat this from the start","go back to the beginning","ye gaana dobara chala","ye gana dobara chala" -> return Transport("restart")
            "ye wala repeat kar","repeat it","put it on repeat" -> return Repeat(2)
            "turn on repeat","repeat the playlist" -> return Repeat(1)
            "play in order" -> return Shuffle(false)
            "shuffle it","shuffle them" -> return Shuffle(true)
            "add this to favourites","add this to favorites","add it to my favourites","add it to my favorites","like it","like this one" -> return Like(true)
            "mute","mute it","mute the music","silence the music" -> return Local.MUTE
            "unmute","unmute it","restore previous volume","unmute the music" -> return Local.UNMUTE
            "half volume","set volume to half" -> return SetVolume(50)
            "volume kam kar","volume thoda kam kar","thoda kam kar","awaaz kam karo","volume kam karo" -> return Volume(false)
            "thoda loud kar","volume badhao","volume badha do","volume badha","volume badha kar" -> return Volume(true)
            "go to the middle","skip to the middle","play from halfway" -> return Local.MIDDLE
            "stop after this song","stop playing after this song","stop after this track","pause after this song" -> return StopAfter(1)
            "clear the queue","clear queue","clear my queue","clear upcoming songs" -> return Local.CLEAR_QUEUE
            "remove the next song","remove next song","remove the next track" -> return Local.REMOVE_NEXT
            "add this to the queue","add this to my queue","queue this","play this after the current song" -> return Local.QUEUE_THIS
            "move this song to the top" -> return Local.TOP
            "download this song","download this","download it" -> return Local.DOWNLOAD
            "play my most played songs","play most played songs","play my top songs" -> return Local.MOST_PLAYED
            "play that song from yesterday","play what i listened to yesterday","play yesterday's songs" -> return Local.YESTERDAY
            "show my recent songs","show my history" -> return Local.RECENT
            "what playlist am i listening to","what playlist is this" -> return Local.PLAYLIST_INFO
            "which album is this from","what album is this from" -> return Local.ALBUM_INFO
            "something happier","play something happier" -> return Local.HAPPIER
            "play something by the same singer","play something by the same artist","more by him","more by her","more by them" -> return VoiceCommand.Collection(Source.ARTIST)
            "something similar","play more songs like this" -> return VoiceCommand.Collection(Source.SIMILAR)
            "return to now playing","open now playing" -> return Open("browser-player")
            "open favourites","open favorites" -> return Open("liked")
            "no the other one","no, the other one","the other one","the second one" -> return Local.RETRY
            "play the original, not the remix","play the original not the remix" -> return Version("original")
            "never mind","no thanks","forget that" -> return Cancel
        }
        Regex("""(?:no[, ]+)?(?:play )?(?:the )?($versions)(?: one| version)?""").matchEntire(c)?.let {
            if (c.startsWith("the ") || c.startsWith("no") || c.endsWith(" one") || c.endsWith(" version")) return Version(it.groupValues[1])
        }
        Regex("""(?:stop|pause)(?: playing)? after (.+) songs?""").matchEntire(c)?.let {
            return voiceNumber(it.groupValues[1])?.takeIf { n -> n in 1..100 }?.let(::StopAfter) ?: Clarify
        }
        Regex("""play (from|the last) (.+)""").matchEntire(c)?.let {
            val ms = durationSeconds(it.groupValues[2])?.times(1000L)
            if (ms != null) return if (it.groupValues[1] == "from") SeekTo(ms) else FromEnd(ms)
        }
        Regex("""(reduce|increase|lower|raise) (?:the )?(?:it|volume) by (.+?) (?:percentage points|percent)""").matchEntire(c)?.let {
            val n = voiceNumber(it.groupValues[2])?.takeIf { num -> num in 1..100 } ?: return Unknown
            return ChangeVolumePercent(if (it.groupValues[1] in setOf("reduce","lower")) -n else n)
        }
        Regex("""(create|make) (?:a )?playlist (?:called |named )?(.+)""",RegexOption.IGNORE_CASE).matchEntire(phrase)?.let {
            return PlaylistEdit(it.groupValues[2], Edit.CREATE)
        }
        Regex("""(add|remove) (?:this|it)(?: song)? (?:to|from) (?:my |the )?(.+?) playlist""").matchEntire(c)?.let {
            return PlaylistEdit(it.groupValues[2], if (it.groupValues[1]=="add") Edit.ADD else Edit.REMOVE)
        }
        Regex("""add (.+) songs by (.+)""").matchEntire(c)?.let {
            val n = voiceNumber(it.groupValues[1])?.takeIf { num -> num in 1..10 } ?: return Clarify
            return Discover("songs", it.groupValues[2], enqueue=n)
        }
        Regex("""(?:mujhe )?(.+?) (?:ka koi gaana|ka koi gana|ke gaane|ke gane) (?:chalao|sunao|lagao)""", RegexOption.IGNORE_CASE).matchEntire(phrase)?.let {
            return VoiceCommand.Collection(Source.ARTIST, it.groupValues[1])
        }
        Regex("""(.+?) (?:gaane|gane) (?:chalao|lagao|sunao)""").matchEntire(c)?.let { return Discover(it.groupValues[1]+" songs") }
        Regex("""(?:how about some|put on something from|play something from) (.+)""").matchEntire(c)?.let { return VoiceCommand.Collection(Source.ARTIST,it.groupValues[1]) }
        Regex("""(?:play )?(?:something|some music|songs?) by (.+)""", RegexOption.IGNORE_CASE).matchEntire(phrase)?.let {
            return VoiceCommand.Collection(Source.ARTIST, it.groupValues[1].trim())
        }
        Regex("""play (?:the )?(?:that )?song (?:which|that) goes (.+)""").matchEntire(c)?.let { return Discover(it.groupValues[1], lyric=true) }
        Regex("""play (.+?) but (?:not|don't play) (.+?)(?: songs| ones)?""").matchEntire(c)?.let {
            val terms = it.groupValues[1]
            return if (" by " in terms) Discover("songs",terms.substringAfterLast(" by "),it.groupValues[2])
                else Discover(terms,exclude=it.groupValues[2])
        }
        discovery.matchEntire(c)?.let { return Discover(it.groupValues[1].trim()+" songs") }
        explicitVersion.matchEntire(c)?.let { return PlaySong(it.groupValues[2]+" "+it.groupValues[1]) }
        Regex("""(?i)(?:play that (?:$language) song|that song|get me|can i hear|can i listen to) (.+)""").matchEntire(phrase)?.let { return PlaySong(it.groupValues[1]) }
        Regex("""(?i)(?:put (.+) on|play that (.+) song)""").matchEntire(phrase)?.let { return PlaySong(it.groupValues.drop(1).first(String::isNotBlank)) }
        if (c.startsWith("no, ") && " by " in c) return Correction(phrase.substring(4))
        val parsed = parseSingle(phrase)
        if (parsed != Unknown) return parsed
        if (allowTitle && !controlWords.matches(c) && !negative.containsMatchIn(c)) return PlaySong(phrase)
        return Unknown
    }
}
