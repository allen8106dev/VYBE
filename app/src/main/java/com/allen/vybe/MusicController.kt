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
    internal val voiceLibrary = VoiceLibrary(app)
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
    fun like(track: Track,enabled: Boolean?=null, announce: Boolean=false) {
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
                val message = if(saved)"Added to Liked songs" else "Removed from Liked songs"
                if (announce) reply(message) else mutableMessage.value=message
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
    private var phoneCapture = false
    private var wakeCapture = false
    private var captureTimeout: Job? = null

    fun phoneListening(active: Boolean) {
        phoneCapture = active
        captureTimeout?.cancel()
        if (active) captureTimeout = scope.launch {
            delay(30_000)
            phoneListening(false)
        }
        mutableEngine.value?.voiceCapture(phoneCapture || wakeCapture)
    }

    fun wakeListening(active: Boolean) {
        wakeCapture = active
        mutableEngine.value?.voiceCapture(phoneCapture || wakeCapture)
    }

    fun handleVoice(spoken: String) = handleRecognized(spoken, null)
    fun handleRecognized(spoken: String, alternative: String?) { voice(spoken, alternative)?.let { mutableVoiceNavigation.value=(mutableVoiceNavigation.value.first+1) to it } }
    private var binding=false
    private val pending=mutableListOf<(BrowserPlaybackService)->Unit>()
    private var searchJob: Job?=null
    private var lastRecorded=""
    private val connection=object: ServiceConnection {
        override fun onServiceConnected(name: ComponentName,binder: IBinder) {
            val service=(binder as BrowserPlaybackService.LocalBinder).service
            service.playerActivity(MainActivity::class.java);mutableEngine.value=service
            service.autoplay(autoplay.value)
            if (phoneCapture || wakeCapture) service.voiceCapture(true)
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
        BrowserPlaybackService.searchRequest = { service, query, play ->
            if (play) playSearch(query, service) else search(query, false, service)
        }
        BrowserPlaybackService.taskRemoved={service ->
            searchJob?.cancel();mutableRequestedSearch.value=null;pending.clear()
            if(mutableEngine.value===service)mutableEngine.value=null
            if(binding){binding=false;app.unbindService(connection)}
        }
        BrowserPlaybackService.destroyed={service ->
            if(mutableEngine.value===service)releaseEngine()
        }
        BrowserPlaybackService.songObserved={song ->
            if (observedTrack?.id != song.id && song.id != "fixture") {
                previousTrack = observedTrack
                observedTrack = app.libraryTrack(song)
            }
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
        voiceLibrary.clear()
        catalog.clear()
        supersede()
        clearQuestion()
        choices = emptyList()
        previousTrack = null
        observedTrack = null
        collectionContext = null
        requestedTitle = null
        recentTitleKey = null
        playbackRequest?.cancel()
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
    private var generation = 0L
    private var confirmation: Pair<Long, () -> Unit>? = null
    private var choices: List<Track> = emptyList()
    private var choiceUntil = 0L
    private var choose: ((Track) -> Unit)? = null
    private var previousTrack: Track? = null
    private var observedTrack: Track? = null
    private var collectionContext: Pair<Long, VoiceCommand.Collection>? = null
    private var requestedTitle: String? = null
    private var contextUntil = 0L
    private var rememberedVolume: Int? = null
    private val preferences = app.getSharedPreferences("voice", 0)
    private var afterStart: List<VoiceCommand> = emptyList()
    private var planJob: Job? = null
    private fun now() = android.os.SystemClock.elapsedRealtime()
    private fun clearQuestion() {
        choose = null
        confirmation = null
        followUp = null
    }

    internal fun supersede() {
        generation++
        planJob?.cancel()
        playbackRequest?.cancel()
        afterStart = emptyList()
        cancelPendingRequest()
    }

    private fun cancelPendingRequest() {
        searchJob?.cancel()
        searchJob = null
        if (mutableRequestedSearch.value?.loading == true) mutableRequestedSearch.value = SearchState()
    }

    fun play(tracks: List<Track>,index: Int=0,shuffle: Boolean=false,stopAtEnd: Boolean=false) {
        supersede()
        startTracks(tracks, index, shuffle, stopAtEnd)
    }

    private fun startTracks(tracks: List<Track>,index: Int=0,shuffle: Boolean=false,stopAtEnd: Boolean=false,
        voice: Boolean=false, context: VoiceCommand.Collection? = null) {
        val token = generation
        val tail = if (voice) afterStart.also { afterStart = emptyList() } else emptyList()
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
                if (token != generation) return@withEngine
                // Keep a late selection inside the service's 100-item queue.
                val start = (selectedIndex - 99).coerceAtLeast(0)
                val queue = ordered.subList(start, minOf(start + 100, ordered.size)).map { it.queueSong(downloaded) }
                service.load(queue.map { it.id },selectedIndex - start,queue.map { it.title },queue.map { it.artist },queue.map { it.artistImage },stopAtEnd=stopAtEnd)
                if(service.snapshot.shuffle!=shuffle)service.command("shuffle")
                collectionContext = context?.let { service.queueVersion to it }
                if (voice) {
                    val selected = queue[selectedIndex - start]
                    val version = service.queueVersion
                    AssistantSession.show(AssistantPhase.EXECUTING, selected.title)
                    scope.launch {
                        val result = withTimeoutOrNull(18000) {
                            BrowserPlaybackService.state.first { state ->
                                state.videoId == selected.id && (state.playing || state.error != null)
                            }
                        }
                        if (token != generation || version != service.queueVersion || service.snapshot.videoId != selected.id) return@launch
                        if (result?.playing == true) {
                            AssistantSession.record("first playback", selected.id)
                            contextUntil = now() + 120000
                            val label = listOf(selected.title,selected.artist).filter(String::isNotBlank).joinToString(" by ")
                            reply("Playing $label")
                            tail.forEach { action ->
                                if (action is VoiceCommand.Like) like(app.libraryTrack(selected),action.enabled,true)
                                else execute(action)
                            }
                        } else fail("Playback hasn't started. Check your connection or try another song.")
                    }
                }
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
        cancelPendingRequest()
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
    private suspend fun restoreVoiceAccount() {
        if (!app.youtube.connected && app.restoreAccount) {
            val name = app.selectedAccountName
            try {
                val grant = app.googleGrant(name)
                val token = grant.accessToken
                if (!app.youtube.connected && app.restoreAccount && app.selectedAccountName == name &&
                    !grant.hasResolution() && !token.isNullOrBlank()) app.youtube.connect(token)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Local files still work without Google. */ }
        }
    }

    private fun reply(text: String) {
        AssistantSession.show(AssistantPhase.COMPLETE, text)
        WakeVoiceService.respond(text)
    }

    private fun fail(text: String) {
        AssistantSession.show(AssistantPhase.ERROR, text)
        WakeVoiceService.respond(text, essential = true)
    }

    private fun ask(text: String) {
        AssistantSession.show(AssistantPhase.ASKING, text)
        WakeVoiceService.respond(text, followUp = true)
    }

    private fun confirm(text: String, action: () -> Unit) {
        confirmation = (now() + preferences.getInt("clarifySeconds",10)*1000L + 3500) to action
        ask(text)
    }

    private fun requestCollection(request: VoiceCommand.Collection) {
        cancelPendingRequest()
        val snapshot = engine.value?.snapshot
        val current = snapshot?.songs?.getOrNull(snapshot.index)?.let { app.libraryTrack(it) }
        searchJob = scope.launch {
            try {
                if (request.source !in setOf(VoiceCommand.Source.LIKES, VoiceCommand.Source.DOWNLOADS, VoiceCommand.Source.RECENT)) {
                    restoreVoiceAccount()
                    check(app.youtube.connected) { "Connect YouTube to play this collection." }
                }
                val resolved = if (request.source == VoiceCommand.Source.ARTIST && request.name.isBlank()) {
                    val artist = current?.artist?.let(RecommendationPolicy::artistName).orEmpty()
                    require(artist.isNotBlank()) { "Play a song with an artist first." }
                    request.copy(name = artist)
                } else request
                val tracks = voiceLibrary.collection(resolved, current).filter(QueueManager::libraryPlayable)
                    .filterNot { request.source == VoiceCommand.Source.ARTIST && request.name.isBlank() && it.id == current?.id }
                if (tracks.isEmpty()) {
                    reply("I couldn't find any playable songs in that collection.")
                    return@launch
                }
                ensureActive()
                val index = when {
                    request.number != null -> request.number - 1
                    request.song.isNotBlank() -> withContext(Dispatchers.Default) {
                        tracks.indexOf(matchSong(request.song, tracks))
                    }
                    else -> 0
                }
                if (index !in tracks.indices) {
                    reply(if (request.number != null) "That collection has ${tracks.size} playable songs."
                        else "I couldn't find ${request.song} in that collection.")
                    return@launch
                }
                ensureActive()
                startTracks(tracks, index, shuffle = request.shuffle, stopAtEnd = true, voice = true, context = resolved)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) {
                reply(if (e is IllegalArgumentException || e is IllegalStateException)
                    e.message ?: "I couldn't open that collection." else "I couldn't load that collection. Check your connection.")
            }
        }
    }

    fun playSearch(query: String, service: BrowserPlaybackService? = null) {
        when (val request = mediaPlayRequest(query)) {
            is VoiceCommand.Collection -> requestCollection(request)
            is VoiceCommand.PlaySong -> playTitle(request.query, service)
            else -> handleVoice(if (query.startsWith("play ", true) || query.equals("play", true)) query else "play $query")
        }
    }

    private fun playTitle(title: String, service: BrowserPlaybackService? = null) {
        if (service != null) search(title, true, service)
        else withEngine { search(title, true, it) }
    }
    private val corrections = VoiceLearning(app)
    private val catalog = VoiceCatalog(app)
    private var recentTitleKey: String? = null
    private var correctUntil = 0L
    private fun titleKey(title: String) = app.selectedAccountName.orEmpty() + "|" + songWords(title)

    private var followUp: VoiceCommand.Ask? = null
    private var followUpUntil = 0L

    private var volumeDirection: VoiceCommand.Volume? = null
    private var volumeUntil = 0L

    private fun resolveVoice(spoken: String): VoiceCommand {
        val pending = followUp
        followUp = null
        val now = android.os.SystemClock.elapsedRealtime()
        val previous = volumeDirection?.takeIf { now < volumeUntil }
        volumeDirection = null
        val answer = pending != null && now <= followUpUntil
        val request = parseVoiceCommand(spoken, allowTitle = answer)
        if (request == VoiceCommand.Unknown && previous != null)
            return VoiceIntentModel.interpret(spoken.trim().lowercase(), previous) ?: request
        if (pending?.source == null || !answer ||
            request !is VoiceCommand.PlaySong || spoken.startsWith("play ", true)) return request
        val name = request.query.lowercase().removePrefix("called ").removePrefix("named ")
        return VoiceCommand.Collection(pending.source, name, pending.shuffle, pending.song, pending.number)
    }

    /** Navigation is returned to the visible screen; transport stays in the service. */
    fun voice(spoken: String, alternative: String? = null): String? {
        if (AssistantSession.state.value.phase !in setOf(AssistantPhase.UNDERSTANDING, AssistantPhase.TRANSCRIBING)) AssistantSession.begin()
        supersede()
        val normalized = spoken.lowercase().trim().trimEnd('.', '!', '?')
        AssistantSession.record("input", "$normalized / " + alternative.orEmpty())
        val pending = confirmation
        confirmation = null
        if (pending != null && pending.first > now() && normalized in setOf("yes", "yes please","confirm","do it","go ahead")) {
            pending.second()
            return null
        }
        val select = choose
        choose = null
        if (select != null && choiceUntil > now()) {
            val song = when (normalized) {
                "yes", "the first one", "first", "first one", "one" -> choices.firstOrNull()
                "the second one", "second", "second one", "the other one", "two" -> choices.getOrNull(1)
                "the third one","three" -> choices.getOrNull(2)
                "the original","original" -> choices.firstOrNull { !it.title.contains("remix",true) }
                else -> if (normalized.startsWith("by ")) choices.singleOrNull { it.artist.contains(normalized.drop(3),true) } else null
            }
            if (song != null) { select(song); return null }
        }
        if ((pending != null || select != null || followUp != null) && normalized in setOf("no","no thanks","never mind","cancel")) {
            clearQuestion()
            return execute(VoiceCommand.Cancel)
        }
        val request = resolveVoice(spoken)
        AssistantSession.record("intent", request.toString())
        return execute(request, alternative, spoken)
    }

    private fun execute(request: VoiceCommand, alternative: String? = null, spoken: String = ""): String? {
        AssistantSession.show(AssistantPhase.EXECUTING, "Working on it")
        if (advanced(request)) return null
        if (request is VoiceCommand.Correction) {
            val key = recentTitleKey
            if (key == null || android.os.SystemClock.elapsedRealtime() > correctUntil ||
                !key.startsWith(app.selectedAccountName.orEmpty() + "|")) {
                reply("Say play followed by the song title first.")
                return null
            }
            search(request.title, true, null, correctionKey = key)
            return "search"
        }
        if (request == VoiceCommand.Unknown) {
            if (spoken.isNotBlank() && plausibleBareTitle(spoken)) resolveBareTitle(spoken)
            else fail("I didn't catch that. Try play and a title.")
            return null
        }
        if (request is VoiceCommand.Ask) {
            val prompt = when (request.source) {
                VoiceCommand.Source.ALBUM -> "Which album?"
                VoiceCommand.Source.PLAYLIST -> "Which playlist?"
                VoiceCommand.Source.ARTIST -> "Which artist?"
                else -> "Which song?"
            }
            followUp = request
            followUpUntil = android.os.SystemClock.elapsedRealtime() + 15000
            ask(prompt)
            return null
        }
        if (request == VoiceCommand.Clarify) {
            reply("Try skip two songs, rewind fifteen seconds, or set a sleep timer for twenty minutes.")
            return null
        }
        if (request is VoiceCommand.Volume || request is VoiceCommand.SetVolume || request is VoiceCommand.ChangeVolumePercent) {
            val audio = app.getSystemService(android.media.AudioManager::class.java)
            val stream = android.media.AudioManager.STREAM_MUSIC
            try {
                if (audio == null || audio.isVolumeFixed) reply("Use the volume controls on your audio device.")
                else {
                    val low = audio.getStreamMinVolume(stream)
                    val high = audio.getStreamMaxVolume(stream)
                    val current = audio.getStreamVolume(stream)
                    val target = when (request) {
                        is VoiceCommand.Volume -> current + if (request.raise) request.steps else -request.steps
                        is VoiceCommand.ChangeVolumePercent -> {
                            val steps = (((high - low) * kotlin.math.abs(request.delta) + 50) / 100).coerceAtLeast(1)
                            current + if (request.delta > 0) steps else -steps
                        }
                        is VoiceCommand.SetVolume -> low + ((high - low) * request.percent + 50) / 100
                        else -> return null
                    }.coerceIn(low, high)
                    fun change() {
                        if (target != current) audio.setStreamVolume(stream, target, 0)
                    }
                    if (target-current > ((high-low)/3).coerceAtLeast(3)) {
                        confirm("That's a large increase. Raise the volume?") {
                            runCatching { change() }.onSuccess { reply("Volume at " + audio.getStreamVolume(stream) + " of $high") }
                                .onFailure { fail("Volume couldn't be changed.") }
                        }
                        return null
                    }
                    change()
                    val actual = audio.getStreamVolume(stream)
                    if (actual != current) {
                        volumeDirection = VoiceCommand.Volume(actual > current)
                        volumeUntil = android.os.SystemClock.elapsedRealtime() + 12000
                    }
                    reply("Volume at " + ((actual-low)*100/(high-low).coerceAtLeast(1)) + " percent")
                }
            } catch (_: SecurityException) { reply("I couldn't change the media volume.") }
            return null
        }
        if (request is VoiceCommand.Autoplay) {
            setAutoplay(request.enabled)
            reply(if (request.enabled) "Autoplay on" else "Autoplay off")
            return null
        }
        if(request==VoiceCommand.DisableWake){app.stopService(Intent(app,WakeVoiceService::class.java));mutableMessage.value="Hey Music is off";return null}
        if (request == VoiceCommand.Cancel) {
            clearQuestion()
            WakeVoiceService.cancel()
            AssistantSession.show(AssistantPhase.CANCELLED,"Cancelled")
            return null
        }
        if (request is VoiceCommand.Collection) { requestCollection(request); return null }
        if (request is VoiceCommand.QueueSong) {
            search(request.query, true, null, queueNext = request.next)
            return null
        }
        if(request is VoiceCommand.Transport) cancelPendingRequest()
        if(request is VoiceCommand.Open){AssistantSession.show(AssistantPhase.READY);return request.screen}
        if (request is VoiceCommand.PlaySong) {
            search(request.query, true, null, alternate = alternative)
            return null
        }
        if(request is VoiceCommand.Search){search(request.query,false,null);return "search"}
        if(request==VoiceCommand.Help){reply("Try play a song, shuffle my liked songs, skip thirty seconds, pause, or ask what song is playing.");return null}
        val service=mutableEngine.value
        if(service==null||service.snapshot.videoId.isBlank()){
            reply("Start a song first, or say play followed by a song and artist.");return null
        }
        when(request){
            is VoiceCommand.Info -> {
                val state = service.snapshot
                reply(when (request) {
                    VoiceCommand.Info.REMAINING -> if (state.duration > 0)
                        spokenTime(state.duration - state.position) + " left." else "Duration unavailable."
                    VoiceCommand.Info.POSITION -> if (state.duration > 0)
                        "${spokenTime(state.position)} of ${spokenTime(state.duration)}." else spokenTime(state.position)
                    VoiceCommand.Info.QUEUE -> "Track ${state.index + 1} of ${state.count}. ${state.count - state.index - 1} left after this."
                    VoiceCommand.Info.PREVIOUS -> state.songs.getOrNull(state.index - 1)?.title ?: "This is the first track."
                    VoiceCommand.Info.ARTIST -> state.artist.ifBlank { "Artist unknown." }
                    VoiceCommand.Info.TIMER -> {
                        val left = state.sleepUntil - android.os.SystemClock.elapsedRealtime()
                        if (service.sleepTracks>0) "Stopping after " + service.sleepTracks + " songs" else if (left > 0) "Stopping in ${spokenTime(left)}." else "No sleep timer set."
                    }
                    VoiceCommand.Info.MODES -> {
                        val mode = when (state.repeat) { 1 -> "all"; 2 -> "one"; else -> "off" }
                        "Shuffle ${if (state.shuffle) "on" else "off"}. Repeat $mode."
                    }
                })
            }
            is VoiceCommand.SkipTracks -> {
                val target = service.snapshot.index + request.delta
                if (target in service.snapshot.songs.indices) service.select(target)
                else reply("You're on track ${service.snapshot.index + 1} of ${service.snapshot.count}.")
            }
            VoiceCommand.NextTitle -> {
                val state = service.snapshot
                val next = when (state.repeat) {
                    2 -> state.songs.getOrNull(state.index)
                    1 -> state.songs.getOrNull(state.index + 1) ?: state.songs.firstOrNull()
                    else -> state.songs.getOrNull(state.index + 1)
                }
                reply(if (next == null) "No more songs queued." else "Up next, ${next.title}")
            }
            VoiceCommand.Identify -> {
                val song = service.snapshot
                reply(listOf(song.title, song.artist).filter(String::isNotBlank).joinToString(" by "))
            }
            is VoiceCommand.Select -> {
                if (request.number in 1..service.snapshot.count) service.select(request.number - 1)
                else reply("There are ${service.snapshot.count} songs in the queue.")
            }
            is VoiceCommand.Like -> service.snapshot.songs.getOrNull(service.snapshot.index)?.let{like(app.libraryTrack(it),request.enabled,true)}
            is VoiceCommand.Transport -> {
                when (request.action) {
                    "restart" -> service.seek(0)
                    "previous" -> {
                        val state = service.snapshot
                        if (state.index > 0) service.select(state.index - 1)
                        else if (state.repeat == 1) service.select(state.count - 1)
                        else { reply("This is the first song."); return null }
                    }
                    else -> service.command(request.action)
                }
                val notice=when(request.action){"pause"->"Paused";"play"->"Resuming playback";"next"->"Next song";"previous"->"Previous song";"restart"->"Restarting song";else->"Playback stopped"}
                AssistantSession.show(AssistantPhase.COMPLETE, notice)
            }
            is VoiceCommand.Shuffle -> {
                if(request.enabled==null||service.snapshot.shuffle!=request.enabled)service.command("shuffle")
                reply(if(service.snapshot.shuffle)"Shuffle on" else "Shuffle off")
            }
            is VoiceCommand.Repeat -> {
                repeat(3){if(service.snapshot.repeat!=request.mode)service.command("repeat")}
                reply(when(request.mode){1->"Repeat all";2->"Repeat this song";else->"Repeat off"})
            }
            is VoiceCommand.SeekTo -> {
                val duration = service.snapshot.duration
                if (duration > 0) service.seek(request.milliseconds.coerceIn(0,duration)) else fail("Duration unavailable.")
            }
            is VoiceCommand.SeekBy -> service.seek((service.snapshot.position + request.milliseconds).coerceAtLeast(0))
            is VoiceCommand.Timer -> {service.sleep(request.minutes);reply(if(request.minutes==0)"Sleep timer cancelled" else "Sleep timer set for ${request.minutes} minutes")}
            else -> Unit
        }
        if (AssistantSession.state.value.phase == AssistantPhase.EXECUTING) AssistantSession.show(AssistantPhase.READY)
        return null
    }
    private fun rankedEvidence() = SongEvidence(favourites.value, recentTracks.value.mapTo(hashSetOf()) { it.id },
        observedTrack?.artist.orEmpty())

    private fun offer(songs: List<Track>, question: String, selected: (Track) -> Unit) {
        if (songs.isEmpty()) { fail("I couldn't find that song. Try the title and artist."); return }
        choices = songs.take(3)
        choiceUntil = now() + preferences.getInt("clarifySeconds",10)*1000 + 3500
        choose = selected
        ask(question)
    }

    private fun resolveBareTitle(text: String) {
        val pool = likedTracks.value + recentTracks.value + mutableRequestedSearch.value?.tracks.orEmpty()
        launchAction(text) {
            val tracks = (pool + app.downloads().map { it.track() }).distinctBy { it.id }
            val ranked = withContext(Dispatchers.Default) { rankSongs(listOf(text), tracks, rankedEvidence()) }
            val candidate = decisive(ranked)
            if (candidate != null && ranked.first().exact) startTracks(listOf(candidate),voice=true)
            else if (ranked.isNotEmpty()) offer(ranked.map { it.track }, "Did you mean " + ranked.first().track.title + "?") {
                startTracks(listOf(it),voice=true)
            } else confirm("Search for $text?") { search(text,true,null) }
        }
    }

    private fun launchAction(label: String, action: suspend () -> Unit) {
        val id = generation
        AssistantSession.show(AssistantPhase.RESOLVING,label)
        planJob = scope.launch {
            try {
                withTimeout(25000) { action() }
            } catch (_: TimeoutCancellationException) {
                if (id==generation) fail("That took too long. Try your downloads.")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (id==generation) fail(if (error is IllegalArgumentException) error.message ?: "Please try again."
                    else "I couldn't complete that. Check your connection.")
            }
        }
    }

    private fun advanced(request: VoiceCommand): Boolean {
        val service = mutableEngine.value
        val state = service?.snapshot
        val current = state?.songs?.getOrNull(state.index)?.let(app::libraryTrack)
        val context = collectionContext?.takeIf { it.first == service?.queueVersion }?.second
        when (request) {
            is VoiceCommand.Plan -> {
                val actions = request.actions
                val first = actions.first()
                val tail = actions.drop(1)
                if (actions.all { it is VoiceCommand.PlaySong }) {
                    launchAction("Building your queue") {
                        val tracks = mutableListOf<Track>()
                        val files = app.downloads().map { it.track() }
                        for (song in actions.filterIsInstance<VoiceCommand.PlaySong>()) {
                            val local = matchSong(song.query,files + likedTracks.value)
                            val hit = local ?: matchSong(song.query,catalog.search(listOf(song.query)))
                            if (hit != null) tracks += hit
                        }
                        require(tracks.isNotEmpty()) { "No matching songs." }
                        startTracks(tracks.distinctBy { it.id },voice=true)
                    }
                } else if (first is VoiceCommand.PlaySong || first is VoiceCommand.Collection || first is VoiceCommand.Discover) {
                    if (tail.any { it !is VoiceCommand.Volume && it !is VoiceCommand.SetVolume && it !is VoiceCommand.ChangeVolumePercent &&
                        it !is VoiceCommand.Like && it !is VoiceCommand.Shuffle && it !is VoiceCommand.Repeat &&
                        it !is VoiceCommand.Timer && it !is VoiceCommand.StopAfter }) { fail("Try those commands separately."); return true }
                    val shuffle = tail.filterIsInstance<VoiceCommand.Shuffle>().lastOrNull()?.enabled
                    afterStart = if (first is VoiceCommand.Collection) tail.filterNot { it is VoiceCommand.Shuffle } else tail
                    execute(if (first is VoiceCommand.Collection && shuffle != null) first.copy(shuffle=shuffle) else first)
                } else {
                    for (action in actions) {
                        execute(action)
                        if (confirmation != null || AssistantSession.state.value.phase == AssistantPhase.ERROR) break
                    }
                }
            }
            is VoiceCommand.Discover -> launchAction(request.terms) {
                restoreVoiceAccount()
                val term = listOf(request.artist,request.terms,if(request.lyric)"lyrics" else "").filter(String::isNotBlank).joinToString(" ")
                val tracks = catalog.query(term).filter {
                    val metadata = songWords(it.title+" "+it.artist)
                    (request.exclude.isBlank() || !metadata.contains(songWords(request.exclude))) &&
                        (request.artist.isBlank() || metadata.contains(songWords(request.artist))) &&
                        it.id != current?.id && suitableDiscovery(it)
                }
                require(tracks.isNotEmpty()) { "I couldn't find a matching song." }
                when {
                    request.lyric -> offer(tracks,"Did you mean " + tracks.first().title + "?") { startTracks(listOf(it),voice=true) }
                    request.enqueue>0 -> { enqueueAll(tracks.take(request.enqueue)); AssistantSession.show(AssistantPhase.READY) }
                    else -> startTracks(tracks,voice=true,stopAtEnd=true)
                }
            }
            is VoiceCommand.PlaylistEdit -> {
                val account = app.selectedAccountName
                val edit = {
                    launchAction(request.name) {
                        require(account==app.selectedAccountName) { "Account changed. Try again." }
                        restoreVoiceAccount()
                        val message = catalog.edit(request,current)
                        voiceLibrary.clear()
                        reply(message)
                    }
                }
                if (request.operation == VoiceCommand.Edit.REMOVE)
                    confirm("Remove " + (current?.title ?: "this song") + " from " + request.name + "?", edit)
                else edit()
            }
            is VoiceCommand.Version -> {
                val title = requestedTitle?.takeIf { contextUntil > now() } ?: current?.title
                if (title == null) fail("Which song?") else search(title.substringBeforeLast(" by ")+" "+request.kind,true,null)
            }
            is VoiceCommand.StopAfter -> if (service!=null && current!=null) {
                service.sleepAfterTracks(request.songs)
                reply(if (request.songs==1) "Stopping after this song." else "Stopping after "+request.songs+" songs.")
            } else fail("Start a song first.")
            is VoiceCommand.FromEnd -> if (state!=null && state.duration>0) {
                service.seek((state.duration-request.ms).coerceAtLeast(0)); AssistantSession.show(AssistantPhase.COMPLETE,"Moved near the end")
            } else fail("Duration unavailable.")
            is VoiceCommand.Local -> when(request) {
                VoiceCommand.Local.MUTE, VoiceCommand.Local.UNMUTE -> {
                    val audio = app.getSystemService(android.media.AudioManager::class.java)
                    val stream = android.media.AudioManager.STREAM_MUSIC
                    val level = audio.getStreamVolume(stream)
                    if (request == VoiceCommand.Local.MUTE) {
                        if (level > 0) rememberedVolume = level
                        execute(VoiceCommand.SetVolume(0))
                    } else {
                        val restore = rememberedVolume
                        if (restore == null) fail("No previous volume saved.")
                        else execute(VoiceCommand.SetVolume(restore * 100 / audio.getStreamMaxVolume(stream).coerceAtLeast(1)))
                    }
                }
                VoiceCommand.Local.REMOVE_NEXT, VoiceCommand.Local.CLEAR_QUEUE -> {
                    if (service == null || state == null || state.index >= state.count-1) fail("Nothing is queued next.")
                    else {
                        val ids = state.songs.map { it.id }
                        val clear = request == VoiceCommand.Local.CLEAR_QUEUE
                        confirm(if(clear)"Clear all upcoming songs?" else "Remove "+state.songs[state.index+1].title+"?") {
                            if (service.snapshot.index != state.index || service.snapshot.songs.map { it.id } != ids) fail("The queue changed.")
                            else {
                                if (clear) service.clearUpcoming() else service.remove(state.index+1)
                                reply(if (clear) "Upcoming songs cleared." else "Removed.")
                            }
                        }
                    }
                }
                VoiceCommand.Local.QUEUE_THIS -> if (current == null) fail("Start a song first.") else reply("This song is already in the queue.")
                VoiceCommand.Local.TOP -> if (state != null && current != null) {
                    service.move(state.index,0);reply("Current track is first.")
                } else fail("Start a song first.")
                VoiceCommand.Local.MIDDLE -> if (state!=null && state.duration>0) execute(VoiceCommand.SeekTo(state.duration/2)) else fail("Duration unavailable.")
                VoiceCommand.Local.PREVIOUS -> if (state!=null && state.index>0) execute(VoiceCommand.Transport("previous"))
                    else previousTrack?.let { startTracks(listOf(it),voice=true) } ?: fail("No previous song available.")
                VoiceCommand.Local.ALBUM_INFO, VoiceCommand.Local.PLAYLIST_INFO -> {
                    val expected = if(request==VoiceCommand.Local.ALBUM_INFO) VoiceCommand.Source.ALBUM else VoiceCommand.Source.PLAYLIST
                    reply(context?.takeIf { it.source==expected }?.name ?: "That information isn't available for this song.")
                }
                VoiceCommand.Local.DOWNLOAD -> {
                    if (current == null || current.source != Source.YOUTUBE) fail("Play a YouTube song first.")
                    else confirm("Download this song using ArgonFetch?") {
                        launchAction("Downloading") {
                            require(app.downloads().none { it.video == current.id }) { "Already downloaded." }
                            app.downloadVideoMp3(current.id,current.title,current.artist)
                            reply("Downloaded " + current.title)
                        }
                    }
                }
                VoiceCommand.Local.HAPPIER -> execute(VoiceCommand.Discover("happy songs",current?.artist?.let(RecommendationPolicy::artistName).orEmpty()))
                VoiceCommand.Local.RETRY -> {
                    val pick = choices.firstOrNull { it.id != current?.id }
                    if (pick == null || contextUntil < now()) fail("Which song?") else startTracks(listOf(pick),voice=true)
                }
                VoiceCommand.Local.RECENT -> {
                    val rows = recentTracks.value.take(3)
                    if (rows.isEmpty()) fail("No recent songs.") else offer(rows,rows.joinToString(", ") { it.title }+". Which one?") { startTracks(listOf(it),voice=true) }
                }
                VoiceCommand.Local.MOST_PLAYED, VoiceCommand.Local.YESTERDAY -> launchAction("Checking history") {
                    val dao = app.database.library()
                    val today = java.time.LocalDate.now()
                    val rows = if (request==VoiceCommand.Local.MOST_PLAYED) dao.mostPlayed()
                        else dao.playedBetween(today.minusDays(1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(),
                            today.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())
                    val songs = rows.map { it.track() }.filter(QueueManager::libraryPlayable)
                    require(songs.isNotEmpty()) { "I didn't find anything in your history." }
                    if (request==VoiceCommand.Local.YESTERDAY && songs.size>1) offer(songs,"Did you mean "+songs.first().title+"?") { startTracks(listOf(it),voice=true) }
                    else startTracks(songs,voice=true,stopAtEnd=true)
                }
            }
            else -> return false
        }
        return true
    }

    private fun search(rawQuery: String,play: Boolean,service: BrowserPlaybackService?, queueNext: Boolean? = null, correctionKey: String? = null, alternate: String? = null) {
        val key = titleKey(rawQuery)
        if (play && queueNext == null) {
            recentTitleKey = correctionKey ?: key
            correctUntil = android.os.SystemClock.elapsedRealtime() + 45000
        }
        val learned = if (play && correctionKey == null) corrections.recall(rawQuery)
            ?: alternate?.let { corrections.recall(it) } else null
        val query = learned ?: if (play) spokenSongTitle(rawQuery) else rawQuery
        val candidates = if (learned != null) listOf(query) else
            listOfNotNull(query, alternate?.let(::spokenSongTitle)).distinctBy(::songWords)
        if (query.isBlank()) { reply("Which song?"); return }
        val token = generation
        val savedTail = afterStart
        fun deliver(track: Track) {
            if (correctionKey != null && titleKey(rawQuery) == key) corrections.remember(correctionKey,query)
            if (queueNext == null) {
                requestedTitle = query
                contextUntil = now()+120000
                afterStart = savedTail
                startTracks(listOf(track),voice=true)
            } else {
                val current = engine.value?.snapshot
                if (current?.songs?.any { app.libraryId(it.id)==track.id } == true) reply("Already in the queue.")
                else {
                    enqueue(track,queueNext)
                    val active = generation
                    scope.launch {
                        val done = withTimeoutOrNull(5000) {
                            BrowserPlaybackService.state.first { state -> state.songs.any { app.libraryId(it.id)==track.id } }
                        }
                        if (active == generation) {
                            if (done == null) fail("Couldn't add that song.") else reply("Queued "+track.title)
                        }
                    }
                }
            }
        }
        searchJob?.cancel()
        AssistantSession.show(AssistantPhase.RESOLVING,query)
        searchJob=scope.launch {
            mutableRequestedSearch.value=SearchState(query,loading=true,submitted=true)
            service?.reportError(null)
            try {
                if (play) {
                    val files = try { app.downloads().map { it.track() } }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { emptyList() }
                    val local = (files + (likedTracks.value + recentTracks.value).filter { it.source == Source.YOUTUBE && app.youtube.connected }).distinctBy { it.id }
                    val evidence = rankedEvidence()
                    val cached = voiceLibrary.cached()
                    val localRank = withContext(Dispatchers.Default) { rankSongs(candidates,cached+local,evidence) }
                    val quick = decisive(localRank)?.takeIf { localRank.first().exact }
                    if (quick != null) {
                        choices = localRank.take(3).map { it.track }
                        mutableRequestedSearch.value = SearchState(query,submitted=true,tracks=choices)
                        deliver(quick)
                        return@launch
                    }
                    withTimeoutOrNull(4500) { restoreVoiceAccount() }
                    val fromList = try { withTimeoutOrNull(2400) { voiceLibrary.find(candidates) } }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { null }
                    val hit = fromList ?: decisive(localRank)
                    if (hit != null) {
                        choices = listOf(hit)
                        mutableRequestedSearch.value = SearchState(query, submitted = true, tracks = choices)
                        deliver(hit)
                        return@launch
                    }
                } else restoreVoiceAccount()
                check(app.youtube.connected) { "Connect YouTube in RiffPlum Settings to search for songs." }
                val page = if (play) SearchPage(withTimeout(14000) { catalog.search(candidates) }) else app.youtube.search(query)
                val results=page.tracks.filter { it.available }
                check(results.isNotEmpty()) { "No songs found. Try the title and artist." }
                app.database.library().saveSongs(results.map(SongEntity::from))
                ensureActive()
                if (token != generation) return@launch
                mutableRequestedSearch.value=SearchState(query,submitted=true,tracks=results,channels=page.channels,next=page.next)
                if (play) {
                    val evidence = rankedEvidence()
                    val ranked = withContext(Dispatchers.Default) { rankSongs(candidates,results,evidence) }
                    ensureActive()
                    AssistantSession.record("ranking",ranked.take(3).joinToString { it.track.title + " " + it.score })
                    choices = ranked.take(3).map { it.track }
                    val song = decisive(ranked)
                    if (song != null) deliver(song)
                    else if (ranked.isNotEmpty()) {
                        val question = if (choices.size > 1) "Which one? " + choices.take(2).joinToString(" or ") { it.title.take(32) + " by " + it.artist.take(25) } + "?"
                            else "Did you mean "+choices.first().title+" by "+choices.first().artist+"?"
                        offer(choices,question,::deliver)
                    } else {
                        followUp = VoiceCommand.Ask(null)
                        followUpUntil = now() + 15000
                        ask("I couldn't match that. What's the title and artist?")
                    }
                } else if(service!=null) {
                    val downloaded=try { app.downloads().mapNotNull { song -> song.video?.let { it to song } }.toMap() }
                        catch(cancelled: CancellationException) { throw cancelled }
                        catch(_: Exception) { emptyMap() }
                    service.prepareSongs(results.map { it.queueSong(downloaded) })
                }
            } catch (_: TimeoutCancellationException) {
                mutableRequestedSearch.value = SearchState(query,submitted=true,error="Search timed out")
                fail("Search timed out. Try your downloads.")
            } catch(cancelled: CancellationException){throw cancelled}
            catch(error: Exception) {
                val message=if(error is IllegalStateException) error.message ?: "No match." else "Check your connection or try downloads."
                mutableRequestedSearch.value=SearchState(query,submitted=true,error=message)
                fail(message)
            }
        }
    }
}

fun QueueSong.track()=Track(id,title,artist,artworkUri=youtubeArtwork(id),artistArtworkUri=artistImage.ifBlank { null })

data class RecommendationState(val inspiration: String?=null, val tracks: List<Track> = emptyList(),val loading: Boolean=false,val message: String?=null)
private data class AutoplaySeed(val id: String,val songs: List<QueueSong>,val index: Int,val repeat: Int,val playing: Boolean)
