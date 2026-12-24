package com.allen.vybe

import android.os.SystemClock
import com.allen.vybe.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

private fun words(value: String) = songWords(value)

/** Accessed from the controller's main scope. Only fetch playlist contents on a play request. */
internal class VoiceLibrary(private val app: MuseApplication) {
    private val cache = mutableMapOf<String, List<Track>>()
    private var owner: String? = null
    private var expires = 0L
    private var generation = 0L
    private var playlists: List<MusicPlaylist>? = null

    fun clear() {
        generation++
        cache.clear()
        playlists = null
        owner = null
    }

    fun update(lists: List<MusicPlaylist>) {
        clear()
        owner = app.selectedAccountName
        expires = SystemClock.elapsedRealtime() + 300_000
        playlists = lists
    }

    fun remember(id: String, songs: List<Track>) {
        if (owner == app.selectedAccountName) cache[id] = songs
    }

    suspend fun collection(r: VoiceCommand.Collection, current: Track?): List<Track> {
        val dao = app.database.library()
        val key = words(r.name)
        return when (r.source) {
            VoiceCommand.Source.LIKES -> dao.likedSongs().first().map { it.track() }
            VoiceCommand.Source.RECENT -> dao.recentSongs().first().map { it.track() }
            VoiceCommand.Source.DOWNLOADS -> app.downloads().map { it.track() }
            VoiceCommand.Source.SIMILAR -> {
                val seed = requireNotNull(current) { "Play a song first." }
                app.youtube.recommendations(seed).filter { it.id != seed.id }
            }
            VoiceCommand.Source.PLAYLIST -> {
                if (owner != app.selectedAccountName || SystemClock.elapsedRealtime() >= expires) clear()
                val lists = playlists ?: app.youtube.playlists().also { update(it) }
                val matches = lists.filter { words(it.title) == key }.ifEmpty {
                    lists.filter { " ${words(it.title)} ".contains(" $key ") }
                }
                require(matches.isNotEmpty()) { "I couldn't find that playlist." }
                require(matches.size == 1) { "Several playlists match. Say the full playlist name." }
                val id = matches.single().id
                cache[id] ?: app.imports.merge(id, app.youtube.albumTracks(id)).also { remember(id, it) }
            }
            VoiceCommand.Source.ALBUM -> {
                val title = words(r.name.substringBeforeLast(" by "))
                val artist = words(r.name.substringAfterLast(" by ", ""))
                val album = app.youtube.albumPlaylists(r.name).mapNotNull { album ->
                    val label = words(album.title)
                    val publisher = words(album.publisher)
                    if (!" $label ".contains(" $title ")) return@mapNotNull null
                    if (artist.isNotEmpty() && !" $label $publisher ".contains(" $artist ")) return@mapNotNull null
                    var score = if (label == title) 10 else 0
                    if (artist.isNotEmpty() && publisher == artist) score += 6
                    if (label.contains("full album")) score += 3
                    if (listOf("cover", "karaoke", "reaction").any { it in label && it !in title }) score -= 12
                    album to score
                }.maxByOrNull { it.second }?.first
                requireNotNull(album) { "I couldn't find that album. Try its name and artist." }
                app.youtube.albumTracks(album.id)
            }
            VoiceCommand.Source.ARTIST -> app.youtube.voiceSongs(r.name + " songs").filter {
                " ${words(it.artist)} ${words(it.title)} ".contains(" $key ")
            }
        }
    }

    fun cached(): List<Track> =
        if (owner == app.selectedAccountName && SystemClock.elapsedRealtime() < expires) cache.values.flatten() else emptyList()

    suspend fun find(queries: List<String>): Track? {
        if (!app.youtube.connected) return null
        if (owner != app.selectedAccountName || SystemClock.elapsedRealtime() >= expires) clear()
        val lists = playlists ?: app.youtube.playlists().also { update(it) }
        val version = generation
        val ids = lists.map { it.id }
        val existing = ids.mapNotNull { cache[it] }
        withContext(Dispatchers.Default) { matchCandidates(queries, existing.flatten()) }?.let { return it }
        for (batch in ids.filterNot(cache::containsKey).chunked(3)) {
            val pages = coroutineScope {
                batch.map { id ->
                    async {
                        try { id to app.imports.merge(id, app.youtube.albumTracks(id)) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { null }
                    }
                }.awaitAll().filterNotNull()
            }
            if (version != generation) {
                // A simultaneous library refresh may have finished during the initial lookup.
                if (owner != app.selectedAccountName || playlists != lists) return null
            }
            for ((id, tracks) in pages) cache[id] = tracks
            val hit = withContext(Dispatchers.Default) { matchCandidates(queries, pages.flatMap { it.second }) }
            if (hit != null) return hit
        }
        return null
    }
}
