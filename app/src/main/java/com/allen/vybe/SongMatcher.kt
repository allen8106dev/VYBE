package com.allen.vybe

import com.allen.vybe.domain.QueueManager
import com.allen.vybe.domain.RecommendationPolicy
import com.allen.vybe.domain.Track
import java.text.Normalizer

// Strip Latin accents only. Indic vowel signs are part of the word.
private val accents = Regex("""(?<=[a-z])\p{M}+""")
private val nonLatin = Regex("""[\u0370-\u1fff\u3040-\ud7ff]""")
private val romanizer by lazy {
    runCatching { android.icu.text.Transliterator.getInstance("Any-Latin; Latin-ASCII") }.getOrNull()
}

private fun romanized(text: String): String {
    if (!nonLatin.containsMatchIn(text)) return text
    val converter = romanizer ?: return text
    return synchronized(converter) { converter.transliterate(text) }
}
private val separators = Regex("""[^\p{L}\p{M}\p{N}]+""")
private val annotations = Regex("""(?i)[(\[][^)\]]*(?:official|lyrics?|audio|video|visuali[sz]er|remaster)[^)\]]*[)\]]""")
private val unrelated = Regex("""\b(?:reaction|reacts to|tutorial|interview|explained|behind the scenes|dance challenge|shorts|vlog|review|trailer|podcast|full movie|making of|compilation|playlist|full album|nonstop|ringtone|teaser)\b""")
private val versions = Regex("""\b(?:karaoke|instrumental|cover|remix|mashup|slowed|sped up|lofi|lo fi|nightcore|live|acoustic|reverb|8d)\b""")
private val official = Regex("""\b(?:official|original|full song|audio|music video)\b""")
private val repeatedVowels = Regex("a{2,}")
private val metadata = Regex("""\b(?:official|music video|video|audio|full song|lyrics?|lyrical|hd|4k)\b""")
private val spaces = Regex(" +")
private val splitTitle = Regex("""\s*[-|:()\[\]]\s*""")

internal fun songWords(value: String) = Normalizer.normalize(value.lowercase(), Normalizer.Form.NFD)
    .replace(accents, "").replace("\u2019", "").replace("'", "").replace("&", " and ")
    .replace(separators, " ").trim()

private fun artistWords(value: String) = songWords(value
    .replace(Regex("""([a-z])([A-Z])"""), "$1 $2")
    .replace(Regex("""(?i)\s*(?:vevo|- topic)$"""), ""))

private fun folded(value: String) = value.replace(repeatedVowels, "a")
    .replace("ankhein", "ankhen").replace("amkhem", "ankhen").replace("ankhem", "ankhen")

// Common English-decoder word boundaries for these titles. Keep replacements
// anchored to the whole title, never rewrite words inside an unrelated song.
internal fun spokenSongTitle(value: String): String {
    val parts = value.trim().split(Regex("""(?i) by """), limit = 2)
    val title = when (folded(songWords(parts.first())).replace(" ", "")) {
        "\u0917\u0941\u0932\u093e\u092c\u0940\u0906\u0902\u0916\u0947\u0902",
        "\u0917\u0941\u0932\u093e\u092c\u0940\u0906\u0901\u0916\u0947\u0902",
        "gulabiankhen", "gulabiankhe", "gulabianken", "gulabiyankhen",
        "gulabiankhain", "gulabionken", "gulabioncan" -> "Gulabi Aankhen"
        "bailamos", "bytheamonst", "bytheamost", "bytheamos", "bylamos", "buylamos", "bylamose", "bailamose", "bylamas", "bailamosse" -> "Bailamos"
        else -> parts.first()
    }
    return if (title == parts.first()) value.trim() else title + (parts.getOrNull(1)?.let { " by $it" } ?: "")
}

// Use a conservative phonetic fallback only after exact title and artist checks.
private val doubles = Regex("""([a-z])\1+""")
private fun soundKey(value: String) = value.replace(" ", "").replace("ph", "f")
    .replace("sh", "s").replace("kh", "k").replace("th", "t")
    .replace("ee", "i").replace("oo", "u").replace("ai", "y")
    .replace(doubles, "$1")


internal data class RankedSong(val track: Track, val score: Double, val exact: Boolean, val query: String)
internal data class VoiceWeights(val spelling: Double=.44, val sound: Double=.32, val grams: Double=.24)
internal data class SongEvidence(val preferred: Set<String> = emptySet(), val recent: Set<String> = emptySet(),
    val currentArtist: String = "", val weights: VoiceWeights = VoiceWeights())

private fun String.containsWords(phrase: String) = phrase.isNotBlank() && " $this ".contains(" $phrase ")
private val latinOnly = Regex("[a-z ]+")
private val romanSounds = Regex("([aeiou])r$")
private fun phones(s: String): String {
    if (!latinOnly.matches(s)) return s.replace(" ", "")
    return soundKey(s.replace("you","u").replace("view","vu").replace("ci","si").replace("ce","se")
        .replace("ie","i").replace("ee","i").replace("ea","i").replace("her","er")
        .replace("e er","er").replace(romanSounds,"$1"))
}

// Weighted edit similarity with rolling rows. Limit work on long video descriptions.
private fun edit(a: String, b: String): Double {
    if (a == b) return 1.0
    if (a.isEmpty() || b.isEmpty() || maxOf(a.length,b.length)>96) return 0.0
    val row = DoubleArray(b.length + 1) { it.toDouble() }
    for (i in a.indices) {
        var diagonal = row[0]
        row[0] = i + 1.0
        for (j in b.indices) {
            val old = row[j+1]
            val cost = when {
                a[i] == b[j] -> 0.0
                a[i] in "aeiou" && b[j] in "aeiou" -> .45
                else -> 1.0
            }
            row[j+1] = minOf(row[j]+1, old+1, diagonal+cost)
            diagonal = old
        }
    }
    return 1 - row.last()/maxOf(a.length,b.length)
}
private fun similarity(a: String, b: String, weights: VoiceWeights): Double {
    val x = a.replace(" ","")
    val y = b.replace(" ","")
    if (x == y) return 1.0
    if (minOf(x.length,y.length)<5 || maxOf(x.length,y.length)>minOf(x.length,y.length)*1.5) return 0.0
    val xx=x.windowed(2).toSet()
    val yy=y.windowed(2).toSet()
    val grams=2.0*xx.count { it in yy }/(xx.size+yy.size)
    val phoneA=phones(a)
    val phoneB=phones(b)
    if (phoneA == phoneB && phoneA.length >= 5) return .94
    return (weights.spelling*edit(x,y)+weights.sound*edit(phoneA,phoneB)+weights.grams*grams) /
        (weights.spelling+weights.sound+weights.grams)
}
private val requestedVersion = Regex("""\b(original|acoustic|studio|unplugged|karaoke|instrumental|cover|remix|mashup|slowed|sped up|lofi|lo fi|nightcore|live|reverb|8d|bass boosted)\b""")
private val nonStudio = setOf("original","studio")
private val titleNoise = Regex("""\b(?:version|recording|mix)\b""")

internal fun searchVariants(queries: List<String>): List<String> = queries.flatMap { raw ->
    val original = raw.trim()
    val canonical = spokenSongTitle(original)
    listOf(canonical, original, romanized(original))
}.filter(String::isNotBlank).distinctBy(::songWords).take(4)

internal fun rankSongs(queries: List<String>, tracks: List<Track>, evidence: SongEvidence = SongEvidence()): List<RankedSong> {
    val pool = tracks.asSequence().filter(QueueManager::libraryPlayable).distinctBy { it.id }.toList()
    val top = mutableMapOf<String,RankedSong>()
    val weights = evidence.weights
    for ((index, query) in searchVariants(queries).withIndex()) {
        val request = folded(songWords(romanized(query)))
        val full = request.substringBeforeLast(" by ")
        val artist = request.substringAfterLast(" by ","")
        val wanted = requestedVersion.findAll(full).map { it.value }.toSet()
        val base = full.replace(requestedVersion," ").replace(titleNoise," ").replace(spaces," ").trim().ifBlank { full }
        if (base.isBlank()) continue
        for ((position,track) in pool.withIndex()) {
            val display=romanized(track.title)
            val raw=folded(songWords(display))
            val channel=folded(artistWords(romanized(RecommendationPolicy.artistName(track.artist))))
            val combined="$raw $channel"
            if (raw != request && artist.isNotBlank() && !combined.containsWords(artist) &&
                !combined.replace(" ","").contains(artist.replace(" ",""))) continue
            if (unrelated.findAll(raw).any { !request.containsWords(it.value) }) continue
            val offered = requestedVersion.findAll(raw).map { it.value }.toSet()
            if (!offered.containsAll(wanted - nonStudio)) continue
            if ((offered - nonStudio - wanted).isNotEmpty() && raw != full) continue
            fun strip(s: String) = s.replace(metadata," ").replace(requestedVersion," ").replace(titleNoise," ")
                .replace(spaces," ").trim().removePrefix("$channel ").removeSuffix(" $channel").trim()
            val name = folded(songWords(display.replace(annotations," ")))
            val main = strip(name)
            val sections = display.split(splitTitle,limit=8).map { strip(folded(songWords(it))) }.filter { it.isNotBlank() && it != channel }
            val exact = raw == request || name == full || main == base || base in sections ||
                "$channel $main" == base || "$main $channel" == base
            val score = when {
                exact -> 1.0
                main.replace(" ","") == base.replace(" ","") -> .97
                main.containsWords(base) && (' ' in base || artist.isNotBlank()) -> .87
                else -> (sections + main).maxOfOrNull { similarity(base,it,weights) } ?: 0.0
            }
            if (score < .66) continue
            val quality = (if (track.artist.endsWith(" - Topic",true) || track.artist.endsWith("VEVO",true)) .026 else 0.0) +
                (if (official.containsMatchIn(raw)) .012 else 0.0) - (if ("lyrics" in raw) .012 else 0.0) +
                (if (track.id in evidence.preferred) .038 else 0.0) + (if (track.id in evidence.recent) .018 else 0.0) +
                (if (channel.isNotBlank() && channel == artistWords(evidence.currentArtist)) .018 else 0.0) +
                (if ("original" in wanted && "original" in offered) .04 else 0.0) +
                .008 / (1+position) - .008 * index
            val total = if (exact) 1 + quality else (score + quality).coerceAtMost(.979)
            if (total > (top[track.id]?.score ?: 0.0)) top[track.id] = RankedSong(track,total,exact,query)
        }
    }
    return top.values.sortedWith(compareByDescending<RankedSong> { it.exact }.thenByDescending { it.score })
}

internal fun decisive(ranked: List<RankedSong>): Track? {
    val best = ranked.firstOrNull() ?: return null
    val other = ranked.getOrNull(1)
    if (best.exact) {
        if (other?.exact == true && best.score-other.score < .012 &&
            !best.track.artist.equals(other.track.artist,true) &&
            songWords(best.track.title) == songWords(other.track.title)) return null
        return best.track
    }
    return best.track.takeIf { best.score >= .81 && (other == null || best.score-other.score >= .065) }
}

internal fun matchCandidates(queries: List<String>, tracks: List<Track>) = decisive(rankSongs(queries,tracks))
internal fun matchSong(query: String, tracks: List<Track>) = matchCandidates(listOf(query), tracks)

internal fun suitableDiscovery(track: Track): Boolean {
    val name = songWords(track.title)
    return QueueManager.libraryPlayable(track) && !unrelated.containsMatchIn(name) && !versions.containsMatchIn(name)
}
