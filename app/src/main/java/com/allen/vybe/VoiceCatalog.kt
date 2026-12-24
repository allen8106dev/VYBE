package com.allen.vybe

import android.os.SystemClock
import com.allen.vybe.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal fun plausibleBareTitle(text: String): Boolean {
    val words = songWords(text)
    return words.length in 3..70 && words.count { it == ' ' } <= 6 &&
        !Regex("""^(?:don t|dont|never|can|what|is|i|we|you|thanks|thank|hello|hey|maybe|how|stop|no|yes|blue|please|not|why|set|turn|play|volume|skip|pause|reduce|increase|cancel|remove|delete|add|open|do|just)(?: |$)""").containsMatchIn(words)
}

internal class VoiceCatalog(private val app: MuseApplication) {
    private val cache = linkedMapOf<String,Pair<Long,List<Track>>>()
    private val permits = Semaphore(2)
    fun clear() = cache.clear()
    suspend fun query(text: String): List<Track> {
        val account = app.selectedAccountName
        val key = account.orEmpty() + "|" + songWords(text)
        cache[key]?.takeIf { it.first > SystemClock.elapsedRealtime() }?.let { return it.second }
        val rows = permits.withPermit { app.youtube.voiceSongs(text) }
        currentCoroutineContext().ensureActive()
        check(account == app.selectedAccountName)
        if (rows.isNotEmpty()) {
            if (cache.size >= 24) cache.remove(cache.keys.first())
            cache[key] = SystemClock.elapsedRealtime() + 180000 to rows
        }
        return rows
    }

    suspend fun search(titles: List<String>): List<Track> = coroutineScope {
        val variants = withContext(Dispatchers.Default) { searchVariants(titles).distinctBy { songWords(it).replace(" ","") }.take(2) }
        AssistantSession.record("queries", variants.joinToString())
        val rows = variants.map { q -> async {
            try { query(q) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        } }.awaitAll().filterNotNull()
        check(rows.isNotEmpty()) { "The music service didn't respond." }
        rows.flatten().distinctBy { it.id }
    }

    suspend fun edit(request: VoiceCommand.PlaylistEdit, current: Track?): String {
        val name = validName(request.name)
        val matches = app.youtube.playlists().filter { songWords(it.title) == songWords(name) }
        if (request.operation == VoiceCommand.Edit.CREATE) {
            require(matches.isEmpty()) { "That playlist already exists." }
            app.youtube.create(name)
            return "Created $name"
        }
        val list = requireNotNull(matches.singleOrNull()) { "Say a unique, complete playlist name." }
        val song = requireNotNull(current) { "Start a song first." }
        val tracks = app.imports.merge(list.id, app.youtube.albumTracks(list.id))
        val same = tracks.filter { it.id == song.id }
        if (request.operation == VoiceCommand.Edit.ADD) {
            require(same.isEmpty()) { "That song is already in $name." }
            if (song.source == Source.DEVICE) app.imports.add(list.id,song,tracks.size)
            else app.youtube.add(list.id,song)
            return "Added to $name"
        }
        val target = requireNotNull(same.singleOrNull()) { "I couldn't identify a unique song to remove." }
        if (target.source == Source.YOUTUBE) app.youtube.remove(list.id,target)
        app.imports.save(list.id, (tracks - target).importSlots())
        return "Removed from $name"
    }
}

internal class VoiceLearning(private val app: MuseApplication) {
    private val data = app.getSharedPreferences("spoken_song_corrections",0)
    private val prefs = app.getSharedPreferences("voice",0)
    private fun eligible(query: String) = prefs.getBoolean("learn",true) &&
        !Regex("""(?i)\b(by|original|remix|live|cover|acoustic|karaoke|instrumental)\b""").containsMatchIn(query)
    fun key(query: String) = app.selectedAccountName.orEmpty()+"|"+songWords(query)
    fun recall(query: String): String? {
        if (!eligible(query)) return null
        val id = key(query)
        if (data.getInt("count:$id",0)<2 || System.currentTimeMillis()-data.getLong("at:$id",0)>60L*86400000) return null
        return data.getString(id,null)
    }
    fun remember(id: String, correction: String) {
        if (!prefs.getBoolean("learn",true) || !id.startsWith(app.selectedAccountName.orEmpty()+"|")) return
        val same = data.getString(id,null).equals(correction,true) && System.currentTimeMillis()-data.getLong("at:$id",0)<60L*86400000
        val count = if (same) data.getInt("count:$id",0)+1 else 1
        data.edit().putString(id,correction).putInt("count:$id",count).putLong("at:$id",System.currentTimeMillis()).apply()
    }
}
