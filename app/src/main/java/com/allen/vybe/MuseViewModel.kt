package com.allen.vybe

import android.app.Application
import android.app.PendingIntent
import android.os.SystemClock
import com.google.android.gms.common.api.ApiException
import com.allen.vybe.auth.authorizationErrorMessage
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.allen.vybe.catalog.*
import com.allen.vybe.data.*
import com.allen.vybe.library.migratePlaylists
import com.allen.vybe.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

 data class SearchState(val query: String = "", val loading: Boolean = false, val submitted: Boolean = false, val tracks: List<Track> = emptyList(), val channels: List<Channel> = emptyList(), val next: String? = null, val error: String? = null)
data class PlaylistState(val playlist: MusicPlaylist? = null, val tracks: List<Track> = emptyList(), val loading: Boolean = false, val error: String? = null)
data class AccountState(val connected: Boolean = false, val loading: Boolean = false, val error: String? = null, val name: String? = null)

class MuseViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MuseApplication
    private val dao = app.database.library()
    val music = app.music
    val pendingCount = dao.observePlaylists().map { it.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    private val migration = MutableStateFlow<String?>(null)
    val migrationProgress = migration.asStateFlow()
    val favourites = music.favourites
    val history = dao.history().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val likedSongs=dao.likedSongs().map { rows -> rows.map { it.track() } }.flowOn(Dispatchers.Default).stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),emptyList())
    val recentSongs=dao.recentSongs().map { rows -> rows.map { it.track() } }.flowOn(Dispatchers.Default).stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),emptyList())
    val artists = dao.artists().map { rows -> rows.map { it.name }.toSet() }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())
    val recentSearches = app.preferences.recentSearches.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val reducedMotion = app.preferences.reducedMotion.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    private val mutableSearch = MutableStateFlow(SearchState()); val search = mutableSearch.asStateFlow()
    private val mutablePlaylist = MutableStateFlow(PlaylistState()); val selected = mutablePlaylist.asStateFlow()
    private val mutableAccount = MutableStateFlow(AccountState()); val account = mutableAccount.asStateFlow()
    private val imports = app.imports
    private val mutableCloud = MutableStateFlow<List<MusicPlaylist>>(emptyList())
    val cloud = combine(mutableCloud, imports.entries) { playlists, slots ->
        playlists.map { it.copy(count = it.count + slots[it.id].orEmpty().size) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private suspend fun playlistTracks(id: String) = imports.merge(id, app.youtube.contents(id))
    private val mutableBusy = MutableStateFlow(false); val busy = mutableBusy.asStateFlow()
    private val mutableMessage = MutableStateFlow<String?>(null); val message = mutableMessage.asStateFlow()
    private val pendingAuthorization = MutableStateFlow<PendingIntent?>(null)
    val authorization = pendingAuthorization.asStateFlow()
    private var authorizationJob: Job? = null
    fun authorizationLaunched() { pendingAuthorization.value = null }
    private var requestedAccount: String? = null

    fun canChooseAccount(): Boolean {
        if (requestedAccount != null) return false
        if (mutableBusy.value || migration.value != null) {
            notify("Please finish the playlist update before switching accounts.")
            return false
        }
        return true
    }

    fun authorize(name: String) {
        if (!canChooseAccount()) return
        if (app.youtube.connected && name == app.selectedAccountName) {
            mutableAccount.update { it.copy(connected = true, name = name) }
            notify("Already signed in as $name")
            return
        }
        requestedAccount = name
        authorizationJob?.cancel()
        authorizing()
        authorizationJob = viewModelScope.launch {
            try {
                val result = app.googleGrant(name)
                if (result.hasResolution()) {
                    pendingAuthorization.value = requireNotNull(result.pendingIntent)
                } else completeAuthorization(result.accessToken)
            } catch (e: Exception) { if (e is CancellationException) throw e; authFailed(e) }
        }
    }
    private var searchJob: Job? = null
    private var searchGeneration = 0L
    private var musicSearchGeneration = 0L
    private var lastLiveSearchAt = 0L
    private val searchCache = linkedMapOf<String, SearchPage>()
    private var playlistJob: Job? = null
    private var cloudJob: Job? = null
    private var operationJob: Job? = null
    fun clearMessage() { mutableMessage.value = null }
    fun notify(text: String) { mutableMessage.value = text }
    fun authorizing() { mutableAccount.update { it.copy(loading = true, error = null) } }

    fun authCancelled() {
        requestedAccount = null
        mutableAccount.update { it.copy(loading = false) }
    }

    fun authFailed(cause: Throwable? = null) {
        requestedAccount = null
        val message = authorizationErrorMessage((cause as? ApiException)?.statusCode)
        mutableAccount.update { it.copy(loading = false, error = message) }
        if (mutableAccount.value.connected) notify(message)
    }

    fun completeAuthorization(token: String?) {
        val name = requestedAccount ?: return
        requestedAccount = null
        if (token.isNullOrBlank()) { authFailed(); return }
        connect(token, name)
    }

    private fun connect(token: String, name: String?) {
        // Leave the previous session intact until Google grants access to the chosen account.
        val switching = app.youtube.connected
        if (switching) {
            music.disconnect()
            cloudJob?.cancel()
            playlistJob?.cancel()
            operationJob?.cancel()
            mutableBusy.value = false
            migration.value = null
            mutableCloud.value = emptyList()
            mutablePlaylist.value = PlaylistState()
            mutableSearch.value = SearchState()
        }
        searchGeneration++; searchJob?.cancel(); searchCache.clear()
        app.rememberAccount(name)
        app.youtube.connect(token)
        mutableAccount.value = AccountState(connected = true, name = name)
        refreshCloud()
        if (switching) notify("Switched to $name")
    }
    fun disconnect(): String? {
        requestedAccount = null
        app.rememberAccount(null)
        migration.value = null
        music.disconnect()
        authorizationJob?.cancel(); pendingAuthorization.value = null
        searchGeneration++; searchJob?.cancel(); playlistJob?.cancel(); cloudJob?.cancel(); operationJob?.cancel()
        searchCache.clear()
        val token = app.youtube.disconnect()
        mutableAccount.value = AccountState(); mutableCloud.value = emptyList()
        mutableSearch.value = SearchState(); mutableBusy.value = false
        if (mutablePlaylist.value.playlist?.cloud == true) mutablePlaylist.value = PlaylistState()
        return token
    }
    private fun error(error: Exception): String {
        if (error is CancellationException) throw error
        if (!app.youtube.connected && mutableAccount.value.connected) {
            mutableAccount.value = AccountState(error = "Authorization expired. Connect YouTube again.")
            mutableCloud.value = emptyList()
            if (mutablePlaylist.value.playlist?.cloud == true) mutablePlaylist.value = PlaylistState()
            mutableSearch.value = SearchState()
        }
        return when(error) {
            is java.io.IOException -> "Network unavailable. Check your connection and retry."
            else -> error.message ?: "The operation failed. Please retry."
        }
    }
    fun refreshCloud() {
        if (!app.youtube.connected) return
        if (migration.value != null) return
        cloudJob?.cancel(); cloudJob = viewModelScope.launch {
            mutableAccount.value = AccountState(true, true, name = app.selectedAccountName)
            try {
                app.migratePlaylists { migration.value = it }
                mutableCloud.value = app.youtube.playlists().also(music.voiceLibrary::update)
                mutableAccount.value = AccountState(true, name = app.selectedAccountName)
            }
            catch (e: Exception) { val message = error(e); mutableAccount.value = mutableAccount.value.copy(loading = false, error = message)
                if (app.youtube.connected) {
                    try { mutableCloud.value = app.youtube.playlists().filterNot {
                        it.description.startsWith("RiffPlum transfer ") || it.description.startsWith("VYBE transfer ")
                    } }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* Keep the original error visible. */ }
                }
            } finally { migration.value = null }
        }
    }
    fun search(query: String, more: Boolean = false) {
        val term = query.trim().take(200); if (term.isBlank()) return
        val previous = mutableSearch.value
        val page = if (more) previous.next ?: return else null
        val cached = if (more) null else searchCache[term]
        val request = ++searchGeneration
        searchJob?.cancel(); searchJob = viewModelScope.launch {
            mutableSearch.value = if (more) previous.copy(loading = true, error = null) else SearchState(term, loading = true, submitted = true)
            try {
                if (request != searchGeneration) return@launch
                if (cached == null && !more) lastLiveSearchAt = SystemClock.elapsedRealtime()
                val result = cached ?: app.youtube.search(term, page)
                if (request != searchGeneration) return@launch
                if (!more && cached == null) cacheSearch(term, result)
                mutableSearch.value = SearchState(term, submitted = true, tracks = if (more) (previous.tracks + result.tracks).distinctBy { it.id } else result.tracks,
                    channels = if (more) (previous.channels + result.channels).distinctBy { it.id } else result.channels, next = result.next)
            } catch (e: Exception) {
                if (request != searchGeneration) return@launch
                val message = error(e); mutableSearch.value = mutableSearch.value.copy(loading = false, error = message, submitted = true)
            }
        }
    }
    fun searchAsYouType(query: String) {
        val raw = query.take(200)
        val term = raw.trim()
        val request = ++searchGeneration
        searchJob?.cancel()
        if (term.length < 2 || !app.youtube.connected) {
            if (!app.youtube.connected) searchCache.clear()
            mutableSearch.value = SearchState(query = raw)
            return
        }
        searchCache[term]?.let { cached ->
            mutableSearch.value = SearchState(query = raw, tracks = cached.tracks, channels = cached.channels, next = cached.next)
            return
        }
        searchJob = viewModelScope.launch {
            mutableSearch.value = SearchState(query = raw, loading = true)
            val throttle = if (lastLiveSearchAt == 0L) 0L else (2500L - (SystemClock.elapsedRealtime() - lastLiveSearchAt)).coerceAtLeast(0L)
            delay(maxOf(500L, throttle))
            if (request != searchGeneration) return@launch
            try {
                lastLiveSearchAt = SystemClock.elapsedRealtime()
                val result = app.youtube.search(term)
                if (request != searchGeneration) return@launch
                cacheSearch(term, result)
                mutableSearch.value = SearchState(query = raw, tracks = result.tracks, channels = result.channels, next = result.next)
            } catch (e: Exception) {
                if (request != searchGeneration) return@launch
                val message = error(e)
                mutableSearch.value = SearchState(query = raw, error = message)
            }
        }
    }
    private fun cacheSearch(query: String, result: SearchPage) {
        searchCache[query] = result
        while (searchCache.size > 8) searchCache.remove(searchCache.keys.first())
    }
    fun recordRecentSearch(track: Track) { viewModelScope.launch { app.preferences.recordSearch(track) } }
    fun removeRecentSearch(id: String) { viewModelScope.launch { app.preferences.removeRecentSearch(id) } }
    fun clearRecentSearches() { viewModelScope.launch { app.preferences.clearSearches() } }
    fun resetSearch() { searchGeneration++; searchJob?.cancel(); mutableSearch.value = SearchState() }
    fun select(id: String) {
        playlistJob?.cancel()
        playlistJob = viewModelScope.launch {
            val cached = mutableCloud.value.find { it.id == id }
            mutablePlaylist.value = PlaylistState(cached, loading = true)
            try {
                val playlist = cached ?: app.youtube.playlists().find { it.id == id }
                checkNotNull(playlist) { "This playlist is no longer available. Refresh your library." }
                mutablePlaylist.value = PlaylistState(playlist, playlistTracks(id).also { music.voiceLibrary.remember(id, it) })
            } catch (e: Exception) {
                val message = error(e)
                mutablePlaylist.value = PlaylistState(cached, error = message)
            }
        }
    }
    private fun action(onError: ((String)->Unit)?=null,block: suspend () -> Unit) {
        if (mutableBusy.value) return
        mutableBusy.value = true
        operationJob = viewModelScope.launch {
            try { block() }
            catch (e: Exception) { val message=error(e);notify(message);onError?.invoke(message) }
            finally { mutableBusy.value = false }
        }
    }
    private suspend fun publish(title: String, description: String, songs: List<Track>) {
        check(app.youtube.connected) { "Connect YouTube in Settings first." }
        require(songs.all { QueueManager.libraryPlayable(it) }) {
            "Remove unavailable tracks before copying this playlist."
        }
        val id = app.youtube.createPrivate(title, description)
        try {
            imports.save(id, songs.importSlots())
            songs.filter { it.source == Source.YOUTUBE }.forEach { app.youtube.appendVideo(id, it.id) }
            notify("Private playlist created on YouTube.")
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            notify("Playlist created on YouTube. Some songs could not be added. ${error(e)}")
        } finally {
            if (app.youtube.connected) refreshCloud()
        }
    }
    fun create(title: String) = action { publish(title, "", emptyList()) }
    fun createAndAdd(title: String, track: Track) = action { publish(title, "", listOf(track)) }
    fun rename(playlist: MusicPlaylist,title: String) = edit(playlist,title,playlist.description)
    fun edit(playlist: MusicPlaylist,title: String,description: String,onSaved: ()->Unit={},onError: (String)->Unit={}) = action(onError) {
        val name=validName(title)
        require(description.length<=5000){"Use a description under 5000 characters."}
        app.youtube.rename(playlist.id,name,description)
        mutablePlaylist.update { if(it.playlist?.id==playlist.id&&it.playlist.cloud==playlist.cloud)it.copy(playlist=playlist.copy(title=name,description=description)) else it }
        if(playlist.cloud)refreshCloud()
        notify("Playlist updated");onSaved()
    }
    fun delete(playlist: MusicPlaylist,onDeleted: ()->Unit={},onError: (String)->Unit={}) = action(onError) {
        app.youtube.delete(playlist.id)
        imports.save(playlist.id, emptyList())
        if(mutablePlaylist.value.playlist?.let{it.id==playlist.id&&it.cloud==playlist.cloud}==true)mutablePlaylist.value=PlaylistState()
        if(playlist.cloud)refreshCloud()
        notify("Playlist deleted");onDeleted()
    }
    fun duplicate(playlist: MusicPlaylist) = action {
        val tracks=playlistTracks(playlist.id)
        publish(playlist.title.take(93) + " (copy)", playlist.description, tracks)
    }
    fun sharePlaylist(playlist: MusicPlaylist,share: (String)->Unit) = action {
        share("${playlist.title}\nhttps://www.youtube.com/playlist?list=${playlist.id}")
    }
    fun queuePlaylist(playlist: MusicPlaylist) = action {
        music.enqueueAll(playlistTracks(playlist.id))
    }
    fun add(playlist: MusicPlaylist, track: Track) = action {
        if (track.source == Source.DEVICE) {
            val size = cloud.value.find { it.id == playlist.id }?.count ?: playlist.count
            imports.add(playlist.id, track, size)
            music.voiceLibrary.clear()
        } else {
            app.youtube.add(playlist.id, track)
            if (playlist.cloud) refreshCloud()
        }
        if (mutablePlaylist.value.playlist?.id == playlist.id) select(playlist.id)
        notify("Added to ${playlist.title}.")
    }
    fun remove(playlist: MusicPlaylist, track: Track) = action {
        val tracks = mutablePlaylist.value.tracks.toMutableList()
        check(mutablePlaylist.value.playlist?.id == playlist.id && tracks.remove(track))
        if (track.source == Source.YOUTUBE) {
            app.youtube.remove(playlist.id, track)
            refreshCloud()
        }
        imports.save(playlist.id, tracks.importSlots())
        music.voiceLibrary.remember(playlist.id, tracks)
        mutablePlaylist.update { if (it.playlist?.id == playlist.id) it.copy(tracks = tracks) else it }
    }
    fun move(playlist: MusicPlaylist, track: Track, index: Int) = action {
        val tracks = mutablePlaylist.value.tracks.toMutableList()
        check(mutablePlaylist.value.playlist?.id == playlist.id && index in tracks.indices)
        val old = tracks.indexOf(track)
        check(old >= 0)
        val oldCloudIndex = tracks.take(old).count { it.source == Source.YOUTUBE }
        tracks.add(index, tracks.removeAt(old))
        val newCloudIndex = tracks.take(index).count { it.source == Source.YOUTUBE }
        if (track.source == Source.YOUTUBE && oldCloudIndex != newCloudIndex)
            app.youtube.move(playlist.id, track, newCloudIndex)
        imports.save(playlist.id, tracks.importSlots())
        music.voiceLibrary.remember(playlist.id, tracks)
        mutablePlaylist.update { if (it.playlist?.id == playlist.id) it.copy(tracks = tracks) else it }
    }
    fun removeDownload(song: DownloadedSong, playing: Boolean) {
        viewModelScope.launch {
            try {
                app.deleteDownload(song)
                if (song.video == null) {
                    val id = song.track().id
                    imports.forget(id)
                    music.voiceLibrary.clear()
                    dao.unlike(id)
                    mutablePlaylist.update { state -> state.copy(tracks = state.tracks.filterNot { it.id == id }) }
                }
                if (playing) music.command("stop")
                notify("Download removed")
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { notify("Could not remove this download.") }
        }
    }
    fun saveAlbum(album: AlbumPlaylist, songs: List<Track>) = action {
        publish(album.title.take(100), "YouTube playlist by ${album.publisher}", QueueManager.playable(songs).distinctBy { it.id })
    }
    private val activeDownloads = MutableStateFlow(emptySet<String>())
    val downloading = activeDownloads.asStateFlow()

    fun downloadMp3(track: Track) {
        if (track.id in activeDownloads.value) {
            notify("Already downloading " + track.title)
            return
        }
        activeDownloads.value += track.id
        viewModelScope.launch {
            try {
                if (app.downloads().any { it.video == track.id }) {
                    notify("Already downloaded")
                    return@launch
                }
                notify("Downloading " + track.title)
                app.downloadVideoMp3(track.id, track.title, track.artist)
                notify("Downloaded " + track.title)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                notify(error.message.takeIf { error is AudioImportFailure } ?: "Could not download " + track.title + ". Try again later.")
            } catch (_: LinkageError) {
                notify("MP3 encoding is unavailable on this device.")
            } finally {
                activeDownloads.value -= track.id
            }
        }
    }
    suspend fun albums(term: String) = app.youtube.albumPlaylists(term)
    suspend fun albumTracks(id: String) = app.youtube.albumTracks(id)
    fun like(track: Track) {music.like(track)}
    fun follow(name: String) = action { if (name in artists.value) dao.unfollow(name) else dao.follow(ArtistEntity(name)) }
    fun clearHistory() = action { dao.clearHistory(); app.preferences.clearSearches(); music.clearRecommendations(); notify("Listening and search history cleared.") }
    fun reducedMotion(value: Boolean) { viewModelScope.launch { app.preferences.reduceMotion(value) } }
    fun play(tracks: List<Track>, index: Int = 0, shuffle: Boolean = false, stopAtEnd: Boolean = false) { music.play(tracks,index,shuffle,stopAtEnd) }
    init {
        viewModelScope.launch { music.requestedSearch.filterNotNull().collect { result ->
            if(result.loading){searchGeneration++;musicSearchGeneration=searchGeneration;searchJob?.cancel();lastLiveSearchAt=SystemClock.elapsedRealtime()}
            if(result.loading||musicSearchGeneration==searchGeneration)mutableSearch.value=result
            if (app.youtube.connected && !mutableAccount.value.connected) refreshCloud()
        } }
        viewModelScope.launch {
            app.youtube.requiresConsent.collect { expired ->
                if (expired && !app.youtube.connected) {
                    music.voiceLibrary.clear()
                    mutableAccount.value = AccountState(error = "Google needs you to reconnect YouTube.")
                    mutableCloud.value = emptyList()
                    searchCache.clear()
                    if (mutablePlaylist.value.playlist?.cloud == true) mutablePlaylist.value = PlaylistState()
                }
            }
        }
        if (app.youtube.connected) refreshCloud()
    }
    fun restoreOnStart() {
        if (requestedAccount != null || !app.restoreAccount || app.youtube.connected || mutableAccount.value.loading ||
            authorizationJob?.isActive == true || app.youtube.requiresConsent.value) return
        authorizationJob=viewModelScope.launch {
            try {
                val name = app.selectedAccountName ?: return@launch
                val result = app.googleGrant(name)
                val token = result.accessToken
                if (!app.youtube.connected && !result.hasResolution() && !token.isNullOrBlank()) connect(token, name)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Settings allows manual retry if Play services is offline. */ }
        }
    }
}
