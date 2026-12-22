package com.allen.vybe

import android.content.*
import android.os.IBinder
import androidx.core.content.ContextCompat
import androidx.room.withTransaction
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.allen.vybe.browser.*
import com.allen.vybe.data.SongEntity
import com.allen.vybe.catalog.SongRecommendations
import com.allen.vybe.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** One application-owned connection; navigation never replaces the browser. */
class MusicController(private val app: MuseApplication) {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val suggestionSource=SongRecommendations(app.youtube)
    private val mutableRecommendations=MutableStateFlow(RecommendationState())
    val recommendations=mutableRecommendations.asStateFlow()
    val autoplay=app.preferences.autoplay.stateIn(scope,SharingStarted.Eagerly,true)
    private var recommendationsJob: Job?=null
    private var queueFillJob: Job?=null
    private var queueFillGeneration=0L
    private var queueFillSeedId: String?=null
    private var playbackRequest: Job?=null
    private var continuationJob: Job?=null
    private var continuationRequest: Pair<Long,String>?=null
    fun setAutoplay(enabled: Boolean) { scope.launch { app.preferences.autoplay(enabled) } }
    private var mixIndex = 0
    fun refreshRecommendations(seed: Track?,refresh: Boolean=false) {
        if(!refresh && recommendationsJob?.isActive==true)return
        recommendationsJob?.cancel()
        recommendationsJob=scope.launch {
            mutableRecommendations.value=mutableRecommendations.value.copy(loading=true,message=null)
            try {
                val recent = recentTracks.value
                val liked = likedTracks.value
                val seeds = withContext(Dispatchers.Default) {
                    RecommendationPolicy.collections(recent, liked).take(6).map { it.first() }
                }.ifEmpty { listOfNotNull(seed) }
                if (refresh) mixIndex++
                val focus = seeds.getOrNull(mixIndex % seeds.size.coerceAtLeast(1))
                val excluded = recent + liked + listOfNotNull(seed)
                val fresh = suggestionSource.songs(focus, excluded, refresh, priority = refresh)
                val cached = suggestionSource.cachedFor(seeds)
                val tracks = withContext(Dispatchers.Default) {
                    RecommendationPolicy.mix(fresh.take(4) + cached + fresh, excluded)
                }
                mutableRecommendations.value = RecommendationState(tracks = tracks,
                    message = if (tracks.isEmpty()) "No new suggestions yet. Try another artist." else null,
                    inspiration = focus?.artist?.let(RecommendationPolicy::artistName))
            } catch(cancelled: CancellationException){mutableRecommendations.value=mutableRecommendations.value.copy(loading=false);throw cancelled}
            catch(_: Exception){mutableRecommendations.value=mutableRecommendations.value.copy(loading=false,message="Suggestions are unavailable. Try again later.")}
        }
    }
    private val mutableEngine=MutableStateFlow<BrowserPlaybackService?>(null)
    val engine=mutableEngine.asStateFlow()
    val currentLibraryId=BrowserPlaybackService.state.map { it.videoId }.distinctUntilChanged().map { app.libraryId(it) }.stateIn(scope,SharingStarted.Eagerly,"")
    val currentSongId=BrowserPlaybackService.state.map{it.videoId}.distinctUntilChanged().stateIn(scope,SharingStarted.Eagerly,"")
    val favourites=app.database.library().favourites().map { rows->rows.map { it.trackId }.toSet() }.flowOn(Dispatchers.Default).stateIn(scope,SharingStarted.Eagerly,emptySet())
    private val recentTracks=app.database.library().recentSongs().map { rows->rows.map { it.track() } }.flowOn(Dispatchers.Default).stateIn(scope,SharingStarted.Eagerly,emptyList())
    private val likedTracks=app.database.library().likedSongs().map { rows->rows.map { it.track() } }.flowOn(Dispatchers.Default).stateIn(scope,SharingStarted.Eagerly,emptyList())
    private val likeLock=Mutex()
    fun libraryTrack(song: QueueSong) = app.libraryTrack(song)
    fun like(track: Track,enabled: Boolean?=null) {
        if(!QueueManager.libraryPlayable(track))return
        scope.launch {
            try {likeLock.withLock {
                val saved=app.database.withTransaction {
                    val dao=app.database.library()
                    val value=enabled?:!dao.isLiked(track.id)
                    dao.saveSongs(listOf(SongEntity.from(track)))
                    if(value)dao.like(com.allen.vybe.data.FavouriteEntity(track.id)) else dao.unlike(track.id)
                    value
                }
                mutableMessage.value=if(saved)"Added to Liked songs" else "Removed from Liked songs"
            }}catch(cancelled: CancellationException){throw cancelled}
            catch(_: Exception){mutableMessage.value="Could not save this song. Try again."}
        }
    }
    private val mutableMessage=MutableStateFlow<String?>(null)
    val message=mutableMessage.asStateFlow()
    private val mutableRequestedSearch=MutableStateFlow<SearchState?>(null)
    val requestedSearch=mutableRequestedSearch.asStateFlow()
    private val mutableVoiceNavigation=MutableStateFlow(0L to "")
    val voiceNavigation=mutableVoiceNavigation.asStateFlow()
    fun handleVoice(spoken: String) { voice(spoken)?.let { mutableVoiceNavigation.value=(mutableVoiceNavigation.value.first+1) to it } }
    private var binding=false
    private val pending=mutableListOf<(BrowserPlaybackService)->Unit>()
    private var searchJob: Job?=null
    private var lastRecorded=""
    private val connection=object: ServiceConnection {
        override fun onServiceConnected(name: ComponentName,binder: IBinder) {
            val service=(binder as BrowserPlaybackService.LocalBinder).service
            service.playerActivity(MainActivity::class.java);mutableEngine.value=service
            service.autoplay(autoplay.value)
            val work=pending.toList();pending.clear();work.forEach { it(service) }
        }
        // Android retains this binding and reconnects it after an unexpected process loss.
        override fun onServiceDisconnected(name: ComponentName) { mutableEngine.value=null }
        override fun onBindingDied(name: ComponentName) {
            releaseEngine()
            withEngine { }
        }
        override fun onNullBinding(name: ComponentName) {
            releaseEngine();pending.clear();mutableMessage.value="Could not connect playback. Try again."
        }
    }
    private fun releaseEngine() {
        mutableEngine.value=null
        if(binding){binding=false;app.unbindService(connection)}
    }
    init {
        scope.launch { autoplay.collect { enabled -> mutableEngine.value?.autoplay(enabled) } }
        scope.launch {
            val seeds=BrowserPlaybackService.state.map {
                AutoplaySeed(it.videoId,it.songs,it.index,it.repeat,it.playing)
            }.distinctUntilChanged()
            combine(engine,seeds) { service,seed -> service to seed }.collectLatest { (service,seed) ->
                if(service==null || !service.isContinuousQueue || !service.needsQueueSuggestions || seed.id=="fixture" || !seed.playing || seed.repeat!=0 || seed.id.isBlank())return@collectLatest
                if(seed.id==queueFillSeedId)return@collectLatest
                // Start topping up near the start of the queue so recommendations are
                // ready well before the listener reaches its current tail.
                if(seed.index < seed.songs.lastIndex-4)return@collectLatest
                requestQueueSuggestions(service,seed.id)
            }
        }
        BrowserPlaybackService.suggestionRequest={service,song -> requestQueueSuggestions(service,song.id)}
        BrowserPlaybackService.searchRequest={service,query,play -> search(query,play,service)}
        BrowserPlaybackService.taskRemoved={service ->
            searchJob?.cancel();mutableRequestedSearch.value=null;pending.clear()
            if(mutableEngine.value===service)mutableEngine.value=null
            if(binding){binding=false;app.unbindService(connection)}
        }
        BrowserPlaybackService.destroyed={service ->
            if(mutableEngine.value===service)releaseEngine()
        }
        BrowserPlaybackService.songObserved={song ->
            if(song.id!=lastRecorded&&song.id!="fixture"&&!song.id.isOfflineSong()){
                lastRecorded=song.id
                scope.launch {
                    app.database.library().saveSongs(listOf(SongEntity.from(song.track())))
                    app.database.library().record(song.id,System.currentTimeMillis())
                }
            }
        }
    }
    fun clearMessage() { mutableMessage.value=null }
    fun disconnect() {
        searchJob?.cancel();queueFillGeneration++;queueFillSeedId=null;queueFillJob?.cancel();continuationJob?.cancel();continuationRequest=null;mutableRequestedSearch.value=null
        clearRecommendations()
    }
    fun clearRecommendations() {
        recommendationsJob?.cancel();suggestionSource.clear();mutableRecommendations.value=RecommendationState()
        mutableEngine.value?.clearSuggestedSongs()
    }
    private fun requestQueueSuggestions(service: BrowserPlaybackService,seedId: String) {
        val version=service.queueVersion
        val key=version to seedId
        if(queueFillSeedId==seedId || !service.isContinuousQueue || !service.needsQueueSuggestions || service.snapshot.videoId!=seedId)return
        if(continuationRequest==key&&continuationJob?.isActive==true)return
        continuationJob?.cancel();continuationRequest=key
        continuationJob=scope.launch {
            try {
                val snapshot=service.snapshot
                val current=snapshot.songs.getOrNull(snapshot.index)?.track() ?: return@launch
                val queued=snapshot.songs.map { it.track() }
                val recent=recentTracks.value+likedTracks.value
                val cached=mutableRecommendations.value.tracks+mutableRequestedSearch.value?.tracks.orEmpty()
                val fallback=RecommendationPolicy.select(cached+recent,queued)
                if (current.id.isOfflineSong()) return@launch
                val online=try { suggestionSource.songs(current,recent+queued) }
                catch(cancelled: CancellationException){throw cancelled}
                catch(_: Exception){emptyList()}
                val tracks=RecommendationPolicy.mix(online+fallback,queued)
                val downloaded=try { app.downloads().mapNotNull { song -> song.video?.let { it to song } }.toMap() }
                    catch(cancelled: CancellationException){throw cancelled}
                    catch(_: Exception){emptyMap()}
                service.offerSuggestions(version,seedId,tracks.map { it.queueSong(downloaded) })
            } catch(cancelled: CancellationException){throw cancelled}
            catch(_: Exception){service.offerSuggestions(version,seedId,emptyList())}
            finally { if(continuationRequest==key)continuationRequest=null }
        }
    }
    fun withEngine(action: (BrowserPlaybackService)->Unit) {
        mutableEngine.value?.let { action(it);return }
        pending+=action
        if(!binding){
            ContextCompat.startForegroundService(app,Intent(app,BrowserPlaybackService::class.java))
            binding=app.bindService(Intent(app,BrowserPlaybackService::class.java),connection,Context.BIND_AUTO_CREATE)
            if(!binding){pending.clear();mutableMessage.value="Could not start playback. Try again."}
        }
    }
    fun play(tracks: List<Track>,index: Int=0,shuffle: Boolean=false,stopAtEnd: Boolean=false) {
        if(tracks.filter(QueueManager::libraryPlayable).isEmpty())return
        playbackRequest?.cancel()
        playbackRequest=scope.launch {
            val downloaded = try {
                app.downloads().mapNotNull { song -> song.video?.let { it to song } }.toMap()
            } catch(cancelled: CancellationException) { throw cancelled }
            catch(_: Exception) { emptyMap() }
            val valid=tracks.filter(QueueManager::libraryPlayable).distinctBy { it.id }
            val fillGeneration=++queueFillGeneration
            queueFillSeedId=null
            recommendationsJob?.cancel()
            queueFillJob?.cancel()
            continuationJob?.cancel();continuationRequest=null
            lastRecorded=""
            val wanted=tracks.getOrNull(index)?.id
            val seed=valid.singleOrNull()?.takeUnless { stopAtEnd || it.id.isOfflineSong() || it.id in downloaded }
            val cachedSuggestions=if(seed!=null)RecommendationPolicy.select(mutableRecommendations.value.tracks,valid,4) else emptyList()
            val fallbackSlots=(4-cachedSuggestions.size).coerceAtLeast(0)
            val searchSuggestions=if(seed!=null)mutableRequestedSearch.value?.takeIf { result -> result.tracks.any { it.id==seed.id } }
                ?.let { result -> RecommendationPolicy.select(result.tracks,valid+cachedSuggestions,fallbackSlots.coerceAtMost(2)) }.orEmpty() else emptyList()
            val historySuggestions=if(seed!=null)RecommendationPolicy.select(recentTracks.value+likedTracks.value,valid+cachedSuggestions+searchSuggestions,(2-searchSuggestions.size).coerceAtLeast(0)) else emptyList()
            val firstSuggestions=(cachedSuggestions+searchSuggestions+historySuggestions).take(4)
            val queueTracks=valid+firstSuggestions
            queueFillSeedId=seed?.id?.takeIf { queueTracks.size<5 }
            val ordered=when {
                shuffle&&valid.size>1 -> valid.shuffled()
                shuffle -> valid+firstSuggestions.shuffled()
                else -> queueTracks
            }
            val selectedIndex=if(shuffle&&valid.size>1)0 else ordered.indexOfFirst { it.id==wanted }.coerceAtLeast(0)
            scope.launch { app.database.library().saveSongs(valid.map(SongEntity::from)) }
            withEngine { service ->
                // Keep a late selection inside the service's 100-item queue.
                val start = (selectedIndex - 99).coerceAtLeast(0)
                val queue = ordered.subList(start, minOf(start + 100, ordered.size)).map { it.queueSong(downloaded) }
                service.load(queue.map { it.id },selectedIndex - start,queue.map { it.title },queue.map { it.artist },queue.map { it.artistImage },stopAtEnd=stopAtEnd)
                if(service.snapshot.shuffle!=shuffle)service.command("shuffle")
                if(seed!=null&&service.snapshot.count<5) {
                    val version=service.queueVersion
                    queueFillJob=scope.launch {
                        try {
                            val online=suggestionSource.songs(seed,queueTracks,priority=true)
                            if(service.queueVersion!=version)return@launch
                            val local=try {
                                (app.database.library().recentSongs().first()+app.database.library().likedSongs().first()).map { it.track() }
                            } catch(cancelled: CancellationException) { throw cancelled }
                            catch(_: Exception) { emptyList() }
                            val searchFallback=mutableRequestedSearch.value?.takeIf { result -> result.tracks.any { it.id==seed.id } }?.tracks.orEmpty()
                            val candidates=RecommendationPolicy.mix(online+mutableRecommendations.value.tracks+local+searchFallback,queueTracks)
                            service.fillQueueWithSuggestions(version,seed.id,candidates.map { it.queueSong(downloaded) })
                        } catch(cancelled: CancellationException) { throw cancelled }
                        catch(_: Exception) { /* Recommendation discovery must never interrupt playback. */ }
                        finally {
                            if(queueFillGeneration==fillGeneration) {
                                queueFillSeedId=null
                                if(service.queueVersion==version && service.isContinuousQueue && service.snapshot.videoId==seed.id && service.needsQueueSuggestions) {
                                    requestQueueSuggestions(service,seed.id)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    fun playDownloads(songs: List<DownloadedSong>, index: Int, shuffle: Boolean = false) {
        if (index !in songs.indices) return
        playbackRequest?.cancel()
        recommendationsJob?.cancel()
        queueFillGeneration++
        queueFillJob?.cancel()
        continuationJob?.cancel()
        val ordered = if (shuffle) songs.shuffled() else songs
        val selected = if (shuffle) 0 else index
        val start = (selected - 99).coerceAtLeast(0)
        val window = ordered.drop(start).take(100)
        withEngine {
            it.load(window.map { song -> "offline:${song.row}" }, selected - start,
                window.map { song -> song.title }, window.map { song -> song.artist }, stopAtEnd = true)
        }
    }
    fun enqueue(track: Track,next: Boolean=false) {
        scope.launch { app.database.library().saveSongs(listOf(SongEntity.from(track))) }
        scope.launch {
            val downloaded=try { app.downloads().mapNotNull { song -> song.video?.let { it to song } }.toMap() }
                catch(cancelled: CancellationException) { throw cancelled }
                catch(_: Exception) { emptyMap() }
            withEngine { it.enqueue(track.queueSong(downloaded),next) }
            mutableMessage.value=if(next)"Playing next: ${track.title}" else "Added to queue"
        }
    }
    fun command(command: String) { withEngine { it.command(command) } }
    fun enqueueAll(tracks: List<Track>) {
        val valid=tracks.filter(QueueManager::libraryPlayable).distinctBy{it.id}
        if(valid.isEmpty()){mutableMessage.value="No playable songs to add";return}
        scope.launch {
            app.database.library().saveSongs(valid.map(SongEntity::from))
            val downloaded=try { app.downloads().mapNotNull { song -> song.video?.let { it to song } }.toMap() }
                catch(cancelled: CancellationException) { throw cancelled }
                catch(_: Exception) { emptyMap() }
            withEngine { service->
                val before=service.snapshot.count
                service.enqueueAll(valid.map{it.queueSong(downloaded)})
                val added=service.snapshot.count-before
                mutableMessage.value=if(added==0)"These songs are already queued, or the 100-song queue is full" else "$added songs added to queue"
            }
        }
    }
    fun playSearch(query: String) { withEngine { search(query,true,it) } }
    /** Navigation is returned to the visible screen; transport stays in the service. */
    fun voice(spoken: String): String? {
        val request=parseVoiceCommand(spoken)
        if(request==VoiceCommand.DisableWake){app.stopService(Intent(app,WakeVoiceService::class.java));mutableMessage.value="Hey Music is off";return null}
        if(request is VoiceCommand.Open)return request.screen
        if(request is VoiceCommand.PlaySong){playSearch(request.query);return "search"}
        if(request is VoiceCommand.Search){search(request.query,false,null);return "search"}
        if(request==VoiceCommand.Help){mutableMessage.value="Try: play a song, pause, resume, next, shuffle, repeat, sleep timer for 30 minutes, or go home.";return null}
        val service=mutableEngine.value
        if(service==null||service.snapshot.videoId.isBlank()){
            mutableMessage.value="Start a song first, or say Play followed by a song and artist.";return null
        }
        when(request){
            is VoiceCommand.Like -> service.snapshot.songs.getOrNull(service.snapshot.index)?.let{like(app.libraryTrack(it),request.enabled)}
            is VoiceCommand.Transport -> {
                if(request.action=="restart")service.seek(0) else service.command(request.action)
                mutableMessage.value=when(request.action){"pause"->"Paused";"play"->"Resuming playback";"next"->"Next song";"previous"->"Previous song";"restart"->"Restarting song";else->"Playback stopped"}
            }
            is VoiceCommand.Shuffle -> {
                if(request.enabled==null||service.snapshot.shuffle!=request.enabled)service.command("shuffle")
                mutableMessage.value=if(service.snapshot.shuffle)"Shuffle on" else "Shuffle off"
            }
            is VoiceCommand.Repeat -> {
                repeat(3){if(service.snapshot.repeat!=request.mode)service.command("repeat")}
                mutableMessage.value=when(request.mode){1->"Repeat all";2->"Repeat this song";else->"Repeat off"}
            }
            is VoiceCommand.SeekBy -> service.seek(service.snapshot.position+request.milliseconds)
            is VoiceCommand.Timer -> {service.sleep(request.minutes);mutableMessage.value=if(request.minutes==0)"Sleep timer cancelled" else "Sleep timer set for ${request.minutes} minutes"}
            else -> Unit
        }
        return null
    }
    private fun search(query: String,play: Boolean,service: BrowserPlaybackService?) {
        searchJob?.cancel();searchJob=scope.launch {
            mutableRequestedSearch.value=SearchState(query,loading=true,submitted=true)
            service?.reportError(null)
            try {
                if(!app.youtube.connected){
                    check(app.restoreAccount) { "Connect YouTube in RiffPlum Settings to search for songs." }
                    val grant=app.googleGrant()
                    check(!grant.hasResolution()&&!grant.accessToken.isNullOrBlank()) { "Connect YouTube in RiffPlum Settings to search for songs." }
                    if (!app.youtube.connected && app.restoreAccount) app.youtube.connect(grant.accessToken!!)
                }
                val page=app.youtube.search(query)
                val results=page.tracks.filter { it.available }
                check(results.isNotEmpty()) { "No songs found for $query. Try another title or artist." }
                app.database.library().saveSongs(results.map(SongEntity::from))
                mutableRequestedSearch.value=SearchState(query,submitted=true,tracks=results,channels=page.channels,next=page.next)
                if(play)this@MusicController.play(results.take(1)) else if(service!=null) {
                    val downloaded=try { app.downloads().mapNotNull { song -> song.video?.let { it to song } }.toMap() }
                        catch(cancelled: CancellationException) { throw cancelled }
                        catch(_: Exception) { emptyMap() }
                    service.prepareSongs(results.map { it.queueSong(downloaded) })
                }
            } catch(cancelled: CancellationException){throw cancelled}
            catch(error: Exception){ val message=error.message?:"Could not find that song. Try again.";mutableRequestedSearch.value=SearchState(query,submitted=true,error=message);service?.reportError(message);mutableMessage.value=message }
        }
    }
}

fun QueueSong.track()=Track(id,title,artist,artworkUri=youtubeArtwork(id),artistArtworkUri=artistImage.ifBlank { null })

data class RecommendationState(val inspiration: String?=null, val tracks: List<Track> = emptyList(),val loading: Boolean=false,val message: String?=null)
private data class AutoplaySeed(val id: String,val songs: List<QueueSong>,val index: Int,val repeat: Int,val playing: Boolean)
