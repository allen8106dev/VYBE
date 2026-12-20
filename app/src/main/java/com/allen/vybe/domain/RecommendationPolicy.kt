package com.allen.vybe.domain

import java.util.Locale

/** Keep discovery new, playable and bounded; repeated uploads of a title count as one song. */
object RecommendationPolicy {
    private val annotations=Regex("\\([^)]*\\)|\\[[^]]*]")
    private val punctuation=Regex("[^\\p{L}\\p{N}]+")
    private val artistSuffix=Regex("(?i)\\s*(- topic|vevo)$")
    private fun title(value: String) = value.lowercase(Locale.ROOT)
        .replace(annotations, "").replace(punctuation, " ").trim()

    fun select(candidates: List<Track>, excluded: List<Track>, limit: Int = 12): List<Track> {
        val ids=excluded.map { it.id }.toSet()
        val titles=excluded.map { title(it.title) }.filter(String::isNotBlank).toSet()
        return QueueManager.playable(candidates).filter { it.id !in ids && title(it.title) !in titles }
            .distinctBy { it.id }.distinctBy { title(it.title) }.take(limit.coerceIn(0,20))
    }

    fun artistName(value: String) = value.replace(artistSuffix, "").trim().ifBlank { value.trim() }

    fun collections(recent: List<Track>, liked: List<Track>): List<List<Track>> {
        val saved = liked.mapTo(hashSetOf()) { it.id }
        val plays = recent.mapTo(hashSetOf()) { it.id }
        return QueueManager.playable(recent + liked).distinctBy { it.id }
            .filter { it.artist.isNotBlank() }
            .groupBy { artistName(it.artist).lowercase(Locale.ROOT) }.values
            .sortedByDescending { songs ->
                songs.sumOf { (if (it.id in saved) 3 else 0) + (if (it.id in plays) 2 else 0) }
            }
    }

    // Preserve relevance within each artist while making room for other artists early.
    fun mix(candidates: List<Track>, excluded: List<Track>): List<Track> {
        val pool = select(candidates, excluded, 20)
        val counts = mutableMapOf<String, Int>()
        return pool.map { track ->
            val artist = artistName(track.artist).lowercase(Locale.ROOT)
            val position = counts.getOrDefault(artist, 0)
            counts[artist] = position + 1
            position to track
        }.sortedBy { it.first }.take(12).map { it.second }
    }

    fun query(seed: Track): String = seed.artist
        .replace(artistSuffix, "").trim().ifBlank { seed.title }.take(160) + " music"
}
