package com.allen.vybe

import android.content.Intent
import androidx.core.net.toUri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import com.allen.vybe.browser.BrowserPlaybackService
import com.allen.vybe.designsystem.*
import com.allen.vybe.domain.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MuseApp(vm: MuseViewModel,onConnect: ()->Unit,onDisconnect: ()->Unit,onSwitchAccount: ()->Unit,incomingSearch: Int=0,incomingVoice: Int=0) {
    var screens by rememberSaveable {mutableStateOf(listOf("home"))}
    val route=screens.last()
    var navigationDirection by rememberSaveable { mutableIntStateOf(1) }
    val screenState=rememberSaveableStateHolder()
    val engine by vm.music.engine.collectAsStateWithLifecycle()
    val reducedMotion by vm.reducedMotion.collectAsStateWithLifecycle()
    val presence=remember { BrowserPlaybackService.state.map { it.videoId.isNotEmpty() }.distinctUntilChanged() }
    val active by presence.collectAsStateWithLifecycle(initialValue=BrowserPlaybackService.latest.videoId.isNotEmpty())
    val message by vm.message.collectAsStateWithLifecycle()
    val musicMessage by vm.music.message.collectAsStateWithLifecycle()
    val snackbar=remember { SnackbarHostState() }
    val context=LocalContext.current
    var options by remember { mutableStateOf<Track?>(null) }
    var adding by remember { mutableStateOf<Track?>(null) }
    var handledVoice by rememberSaveable {mutableIntStateOf(0)}
    var handledVoiceNavigation by rememberSaveable {mutableLongStateOf(0L)}
    val voiceNavigation by vm.music.voiceNavigation.collectAsStateWithLifecycle()
    var handledSearch by rememberSaveable {mutableIntStateOf(0)}
    var consent by rememberSaveable { mutableStateOf(false) }
    var importAudioOnDownloads by rememberSaveable { mutableStateOf(false) }
    fun go(path: String) {
        if(path==route)return
        val topLevel = listOf("home", "search", "library")
        navigationDirection = when {
            path in screens -> -1
            route in topLevel && path in topLevel -> topLevel.indexOf(path).compareTo(topLevel.indexOf(route))
            path in topLevel -> -1
            else -> 1
        }
        if(route=="search")vm.resetSearch()
        screens=if(path in setOf("home","search","library"))listOf("home")+(if(path=="home")emptyList() else listOf(path)) else screens+path
    }
    fun back(){navigationDirection=-1;if(route=="search")vm.resetSearch();screens=if(screens.size>1)screens.dropLast(1) else listOf("home")}
    fun requestYoutubeConnection() { consent = true }
    fun openDownloads(importAudio: Boolean) {
        importAudioOnDownloads = importAudio
        go("downloads")
    }
    BackHandler(screens.size>1){back()}
    fun open(url: String) { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,url.toUri())) }.onFailure { vm.notify("No app can open this link.") } }
    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(it);vm.clearMessage() } }
    LaunchedEffect(musicMessage) { musicMessage?.let { snackbar.showSnackbar(it);vm.music.clearMessage() } }
    LaunchedEffect(incomingSearch) { if(incomingSearch>handledSearch){handledSearch=incomingSearch;go("search")} }
    val phoneVoiceSearch=rememberSongVoiceSearch(onSong=vm.music::handleVoice,onError=vm::notify,onListening=vm.music::phoneListening)
    val voiceSearch: ()->Unit={
        if(WakeVoiceService.state.value.enabled)context.startService(Intent(context,WakeVoiceService::class.java).setAction(WakeVoiceService.ARM))
        else phoneVoiceSearch()
    }
    LaunchedEffect(incomingVoice){if(incomingVoice>handledVoice){handledVoice=incomingVoice;voiceSearch()}}
    LaunchedEffect(voiceNavigation){if(voiceNavigation.first>handledVoiceNavigation){handledVoiceNavigation=voiceNavigation.first;go(voiceNavigation.second)}}
    val play: (Track)->Unit={track ->
        if(route=="search") {
            vm.recordRecentSearch(track)
            vm.play(listOf(track))
        } else {
            val candidates=if(route.startsWith("playlist/"))vm.selected.value.tracks else listOf(track)
            val tracks=if(candidates.any { it.id==track.id })candidates else listOf(track)
            vm.play(tracks,tracks.indexOfFirst { it.id==track.id }.coerceAtLeast(0))
        }
    }
    val likes = vm.favourites.collectAsStateWithLifecycle()
    val current = vm.music.currentLibraryId.collectAsStateWithLifecycle()
    CompositionLocalProvider(LocalTrackFlags provides remember(likes, current) { TrackFlags(likes, current) }) {
    Box(Modifier.fillMaxSize()) {
        BrowserEngineHost(engine)
            AnimatedContent(
                targetState=route,
                contentKey={it=="browser-player"||it=="queue"||it=="browser"},
                modifier=Modifier.fillMaxSize(),
                transitionSpec={
                    if(reducedMotion) return@AnimatedContent (fadeIn(tween(0)) togetherWith fadeOut(tween(0))).using(null)
                    val direction=navigationDirection
                    (when {
                        targetState=="browser-player" && initialState!="browser-player" && direction>0 ->
                            (fadeIn(tween(190,easing=FastOutSlowInEasing))+slideInVertically(tween(240,easing=FastOutSlowInEasing)){it}) togetherWith
                                fadeOut(tween(80,easing=FastOutLinearInEasing))
                        initialState=="browser-player" && targetState!="browser-player" && direction<0 ->
                            fadeIn(tween(100,easing=FastOutSlowInEasing)) togetherWith
                                (fadeOut(tween(80,easing=FastOutLinearInEasing))+slideOutVertically(tween(220,easing=FastOutLinearInEasing)){it})
                        else -> {
                            val enterOffset={ width: Int -> direction*width/18 }
                            val exitOffset={ width: Int -> -direction*width/18 }
                            (fadeIn(tween(160,easing=FastOutSlowInEasing))+slideInHorizontally(tween(190,easing=FastOutSlowInEasing),enterOffset)) togetherWith
                                (fadeOut(tween(80,easing=FastOutLinearInEasing))+slideOutHorizontally(tween(110,easing=FastOutLinearInEasing),exitOffset))
                        }
                    }).using(null)
                },
                label="screen transition"
            ) { scene ->
                // Each animated destination keeps its own viewport for the entire transition.
                // Removing the bottom bar must not resize an entering artwork/lyrics screen.
                Scaffold(snackbarHost={if(scene==route)SnackbarHost(snackbar)},bottomBar={
                    if(scene!="browser-player"&&scene!="queue"&&scene!="browser") Column {
                        val downloading by vm.downloading.collectAsStateWithLifecycle()
                        if (downloading.isNotEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
                        AnimatedVisibility(
                            visible=active,
                            enter=fadeIn(tween(if(reducedMotion)0 else 150))+slideInVertically(tween(if(reducedMotion)0 else 180,easing=FastOutSlowInEasing)){it/5},
                            exit=fadeOut(tween(if(reducedMotion)0 else 100))+slideOutVertically(tween(if(reducedMotion)0 else 140,easing=FastOutLinearInEasing)){it/5}
                        ) {
                            ConnectedBrowserMiniPlayer({go("browser-player")},vm.music::command,vm)
                        }
                        NavigationBar(containerColor=MaterialTheme.colorScheme.background,tonalElevation=0.dp) {
                            listOf(Triple("home","Home",Icons.Rounded.Home),Triple("search","Search",Icons.Rounded.Search),Triple("library","Your library",Icons.Rounded.LibraryMusic)).forEach { (path,label,icon)->
                                NavigationBarItem(selected=scene==path,onClick={go(path)},icon={Icon(icon,label)},label={Text(label)})
                            }
                        }
                    }
                }) { padding ->
                Box(Modifier.fillMaxSize().padding(padding).background(MaterialTheme.colorScheme.background)) {
                AnimatedContent(
                    targetState=scene,
                    transitionSpec={
                        if(reducedMotion) (fadeIn(tween(0)) togetherWith fadeOut(tween(0))).using(null)
                        else {
                            val direction=navigationDirection
                            ((fadeIn(tween(160,easing=FastOutSlowInEasing))+slideInHorizontally(tween(190,easing=FastOutSlowInEasing)){direction*it/18}) togetherWith
                                (fadeOut(tween(80,easing=FastOutLinearInEasing))+slideOutHorizontally(tween(110,easing=FastOutLinearInEasing)){-direction*it/18})).using(null)
                        }
                    },
                    modifier=Modifier.fillMaxSize(),label="destination transition"
                ) { destination ->
                screenState.SaveableStateProvider(destination) {
                when {
                    destination=="home" -> HomeScreen(vm,{go("settings")},{query->if(query.isNotBlank())vm.search(query);go("search")},play,{options=it},{tab->if(tab=="Liked songs")go("liked") else openDownloads(false)},voiceSearch,::requestYoutubeConnection,{go("getting-started")},onSwitchAccount)
                    destination=="search" -> SearchScreen(vm,play,{options=it},{open("https://www.youtube.com/channel/$it")},{requestYoutubeConnection()},onVoice=voiceSearch)
                    destination=="library" -> LibraryScreen(vm,{go("playlist/${it.id}/${it.cloud}")},{go("liked")},::requestYoutubeConnection,::openDownloads,onSwitchAccount)
                    destination=="liked" -> LikedSongsScreen(vm,::back,{options=it})
                    destination=="downloads" -> DownloadsScreen(vm,::back,{options=it},importAudioOnDownloads){importAudioOnDownloads=false}
                    destination=="getting-started" -> GettingStartedScreen(::back,::requestYoutubeConnection){openDownloads(true)}
                    destination.startsWith("playlist/") -> {
                        val parts=destination.split('/')
                        LaunchedEffect(destination) {vm.select(parts.getOrElse(1){""})}
                        PlaylistScreen(vm,::back,{tracks,index,shuffle->vm.play(tracks,index,shuffle,stopAtEnd=true)},{options=it},{go("search")})
                    }
                    destination=="browser-player" -> ConnectedBrowserPlayerScreen(engine,::back,{options=it},{go("queue")},vm,{adding=it},voiceSearch)
                    destination=="queue" -> MusicQueueScreen(engine,::back)
                    destination=="settings" -> SettingsScreen(vm,::back,::requestYoutubeConnection,onDisconnect,{go("browser")},::open,{go("getting-started")},onSwitchAccount)
                    destination=="browser" -> BrowserScreen(::back)
                }
            }
            }
            }
        }
        }
        AssistantOverlay { vm.music.handleVoice("cancel") }
    }
    }
    options?.let { track -> SongActions(vm,track,{options=null},{adding=track;options=null}) { selected ->
        if(route=="search")play(selected)
        else if(route.startsWith("playlist/")) {
            val tracks=vm.selected.value.tracks.takeIf { songs->songs.any { it.id==selected.id } } ?: listOf(selected)
            vm.play(tracks,tracks.indexOfFirst { it.id==selected.id }.coerceAtLeast(0),stopAtEnd=true)
        } else vm.play(listOf(selected))
    } }
    adding?.let { AddToPlaylistDialog(vm,it){adding=null} }
    if(consent)AlertDialog(onDismissRequest={consent=false},title={Text("Connect YouTube")},text={Text("Choose the Google account you want to use. Google will ask you to approve playlist access; RiffPlum never sees your password. Your playlists stay in that YouTube account, while likes and imported audio stay on this device. YouTube music streams in the player. Download MP3 sends the public video URL to ArgonFetch. Downloads and imports stay on this device.")},confirmButton={Button(onClick={consent=false;onConnect()}){Text("Choose Google account")}},dismissButton={TextButton(onClick={consent=false}){Text("Cancel")}})
}


@Composable
fun HomeScreen(vm: MuseViewModel,settings: ()->Unit,search: (String)->Unit,play: (Track)->Unit,more: (Track)->Unit,library: (String)->Unit,voice: ()->Unit={},connect: ()->Unit=settings,guide: ()->Unit={},switchAccount: ()->Unit=settings) {
    val recent by vm.recentSongs.collectAsStateWithLifecycle()
    val liked by vm.likedSongs.collectAsStateWithLifecycle()
    val account by vm.account.collectAsStateWithLifecycle()
    val collections by produceState<List<List<Track>>>(emptyList(), recent, liked) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            RecommendationPolicy.collections(recent, liked).filter { it.size >= 2 }.take(12)
        }
    }
    var artistMix by remember { mutableStateOf<List<Track>?>(null) }
    val feedState = rememberLazyListState()
    val recommendations by vm.music.recommendations.collectAsStateWithLifecycle()
    val queueActive by remember {
        BrowserPlaybackService.state.map { it.videoId.isNotBlank() }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue=BrowserPlaybackService.latest.videoId.isNotBlank())
    LaunchedEffect(account.connected, account.name, recent.firstOrNull()?.id, liked.firstOrNull()?.id, queueActive) {
        // Give the user time to start playback, and don't start discovery traffic while a queue is active.
        delay(5000)
        if(account.connected && !queueActive)
            vm.music.refreshRecommendations(recent.firstOrNull() ?: liked.firstOrNull())
    }
    artistMix?.let { songs ->
        val first = songs.first()
        val mix = AlbumPlaylist(first.id, RecommendationPolicy.artistName(first.artist),
            "Likes and recent plays", first.artistArtworkUri ?: first.artworkUri ?: youtubeArtwork(first.id))
        CollectionTracks(vm, mix, songs, more, mix = true) { artistMix = null }
        return
    }
    LazyColumn(Modifier.fillMaxSize(),state=feedState,contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(bottom=if(account.connected) 0.dp else 20.dp),verticalAlignment=Alignment.CenterVertically) {
                Image(
                    painter = painterResource(R.drawable.riffplum_logo),
                    contentDescription = null,
                    modifier = Modifier.size(40.dp).clip(RoundedCornerShape(11.dp))
                )
                Text("RiffPlum",Modifier.weight(1f).padding(start = 12.dp),style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Black,maxLines=1)
                ActionIcon(Icons.Rounded.Mic,"Voice assistant",click=voice)
                ActionIcon(Icons.Rounded.Settings,"Settings",click=settings)
            }
            if (account.connected) AccountSwitcher(account, switchAccount)
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(Brush.linearGradient(listOf(Color(0xFF281239),Color(0xFF181020),Color(0xFF15101D)))).padding(24.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
                Text("YOUR LISTENING SPACE",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.secondary,letterSpacing=1.2.sp)
                Text(stringResource(R.string.brand_tagline),style=MaterialTheme.typography.displaySmall,fontWeight=FontWeight.Bold,lineHeight=40.sp)
                Text("Find the songs you love and make the library your own.",style=MaterialTheme.typography.bodyMedium,color=Muted)
                Button(onClick={search("")},contentPadding=PaddingValues(horizontal=22.dp,vertical=12.dp)){Icon(Icons.Rounded.Search,null);Spacer(Modifier.width(8.dp));Text("Find music")}
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(top=12.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                CollectionTile("Liked songs",songCount(liked.size),Icons.Rounded.Favorite,Modifier.weight(1f)){library("Liked songs")}
                CollectionTile("Downloads",songCount(rememberDownloads().size),Icons.Rounded.Download,Modifier.weight(1f)){library("Downloads")}
            }
        }
        if(!account.connected)item {
            Card(colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Icon(Icons.Rounded.AccountCircle,null,tint=MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f).padding(horizontal=12.dp)) {
                            Text("Connect your YouTube account",fontWeight=FontWeight.SemiBold)
                            Text("Choose any Google account on this device to find songs and sync playlists.",style=MaterialTheme.typography.bodySmall,color=Muted)
                        }
                    }
                    Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                        Button(onClick=connect){Text("Choose Google account")}
                        TextButton(onClick=guide){Text("How it works")}
                    }
                }
            }
        }
        if (collections.isNotEmpty()) item(key = "artist-mixes") {
            SectionTitle("Artist mixes", "From your likes and recent plays")
            LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                items(collections, key = { it.first().id }) { songs ->
                    val first = songs.first()
                    val artist = RecommendationPolicy.artistName(first.artist)
                    Column(Modifier.width(148.dp).clickable { artistMix = songs }) {
                        Surface(shape = RoundedCornerShape(20.dp)) {
                            Box(Modifier.size(148.dp)) {
                                RemoteArtwork(first.artistArtworkUri ?: first.artworkUri ?: youtubeArtwork(first.id),
                                    artist, Modifier.fillMaxSize(), 320)
                                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                                    listOf(Color.Transparent, Color.Black.copy(alpha = .85f)))))
                                Row(Modifier.align(Alignment.BottomStart).padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, tint = Color.White)
                                    Text("${songs.size} songs", color = Color.White)
                                }
                            }
                        }
                        Text(artist, Modifier.padding(top = 6.dp), maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        if(recent.isNotEmpty()) {
            item {SectionTitle("Back in rotation","Your recently played songs")}
            items(recent.take(8),key={it.id},contentType={"song"}){track->SavedTrackRow(vm,track,{play(track)},{more(track)})}
        }
        if(account.connected) {
            item {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text("Made for your next play",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
                    ActionIcon(Icons.Rounded.Refresh,"Refresh recommendations",enabled=!recommendations.loading) {
                        vm.music.refreshRecommendations(recent.firstOrNull() ?: liked.firstOrNull(),true)
                    }
                }
                recommendations.inspiration?.takeIf { it.isNotBlank() }?.let {
                    Text("Inspired by $it", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                if(recommendations.loading)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(recommendations.tracks.isEmpty()&&!recommendations.loading)Text(recommendations.message ?: "Listen to a song to find more music.",color=Muted,style=MaterialTheme.typography.bodySmall)
            }
            items(recommendations.tracks.take(8),key={"suggested-${it.id}"},contentType={"song"}) { track ->
                SavedTrackRow(vm,track,{vm.play(recommendations.tracks,recommendations.tracks.indexOf(track))},{more(track)})
            }
        }
        item {SectionTitle("Find your mood")}
        item {
            Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
                listOf("Slow mornings" to "Acoustic morning music","After hours" to "Late night chill music","Turn it up" to "Workout music").forEach { (label,query)->
                    Surface(onClick={search(query)},shape=RoundedCornerShape(18.dp),color=MaterialTheme.colorScheme.surfaceVariant,modifier=Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(18.dp),verticalAlignment=Alignment.CenterVertically){Icon(Icons.Rounded.GraphicEq,null,tint=MaterialTheme.colorScheme.primary);Text(label,Modifier.weight(1f).padding(horizontal=14.dp),fontWeight=FontWeight.SemiBold);Icon(Icons.AutoMirrored.Rounded.ArrowForward,null)}
                    }
                }
            }
        }
        item {Spacer(Modifier.height(16.dp))}
    }
}

@Composable
fun CollectionTile(title: String,subtitle: String,icon: androidx.compose.ui.graphics.vector.ImageVector,modifier: Modifier=Modifier,onClick: ()->Unit) {
    Surface(onClick=onClick,modifier=modifier,shape=RoundedCornerShape(22.dp),color=MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){Icon(icon,null,tint=MaterialTheme.colorScheme.primary);Text(title,fontWeight=FontWeight.Bold);Text(subtitle,color=Muted,style=MaterialTheme.typography.bodySmall)}
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongActions(vm: MuseViewModel,track: Track,dismiss: ()->Unit,playlist: ()->Unit,play: (Track)->Unit) {
    val liked by vm.favourites.collectAsStateWithLifecycle()
    val context=LocalContext.current
    val downloads = rememberDownloads()
    val downloading by vm.downloading.collectAsStateWithLifecycle()
    val saved = downloads.firstOrNull { it.video == track.id || "offline:${it.row}" == track.id }
    val imported = track.source == com.allen.vybe.domain.Source.DEVICE
    var deleting by remember(track.id) { mutableStateOf(false) }
    if (deleting && saved != null) {
        AlertDialog(onDismissRequest = { deleting = false }, title = { Text("Delete downloaded file?") },
            text = { Text(if (imported) "Delete ${saved.title}.mp3 and remove it from likes and playlists on this device?"
                else "Delete ${saved.title}.mp3 from ${saved.relativePath.trimEnd('/')}? Your YouTube playlists stay unchanged.") },
            confirmButton = { TextButton(onClick = {
                vm.removeDownload(saved, vm.music.currentSongId.value == "offline:${saved.row}")
                dismiss()
            }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } })
    }
    ModalBottomSheet(onDismissRequest=dismiss) {
        LazyColumn(Modifier.padding(horizontal=20.dp).padding(bottom=28.dp)) { item {
            TrackRow(track,{play(track);dismiss()})
            HorizontalDivider(Modifier.padding(vertical=10.dp))
            ActionRow(Icons.Rounded.PlayArrow,"Play next"){vm.music.enqueue(track,true);dismiss()}
            ActionRow(Icons.AutoMirrored.Rounded.QueueMusic,"Add to queue"){vm.music.enqueue(track);dismiss()}
            ActionRow(if(track.id in liked)Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,if(track.id in liked)"Remove from liked songs" else "Like song"){vm.like(track);dismiss()}
            ActionRow(Icons.AutoMirrored.Rounded.PlaylistAdd,"Add to playlist",playlist)
            if (track.id in downloading) LinearProgressIndicator(Modifier.fillMaxWidth())
            else if (saved == null && !imported) ActionRow(Icons.Rounded.Download, "Download MP3") { vm.downloadMp3(track); dismiss() }
            else if (saved != null) ActionRow(Icons.Rounded.DownloadDone, "Play downloaded song") {
                vm.music.playDownloads(listOf(saved), 0)
                dismiss()
            }
            if (saved != null) ActionRow(Icons.Rounded.DeleteOutline, "Remove download") { deleting = true }
            if (imported && saved != null) ActionRow(Icons.Rounded.Share, "Share audio file") {
                val uri = android.content.ContentUris.withAppendedId(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, saved.row)
                val send = Intent(Intent.ACTION_SEND).setType("audio/mpeg").putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(Intent.createChooser(send, "Share audio file"))
                dismiss()
            }
            if (!imported) ActionRow(Icons.AutoMirrored.Rounded.OpenInNew, "Open in YouTube Music") {
                val uri = "https://music.youtube.com/watch?v=${track.id}".toUri()
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                } catch (_: android.content.ActivityNotFoundException) {
                    vm.notify("Install YouTube Music or a browser to open this song.")
                }
                dismiss()
            }
            if (!imported) ActionRow(Icons.Rounded.Share,"Share song"){
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,"${track.title}\nhttps://www.youtube.com/watch?v=${track.id}"),"Share song"));dismiss()
            }
        } }
    }
}

@Composable
fun ActionRow(icon: androidx.compose.ui.graphics.vector.ImageVector,title: String,onClick: ()->Unit) {
    ListItem(headlineContent={Text(title)},leadingContent={Icon(icon,null,tint=MaterialTheme.colorScheme.primary)},modifier=Modifier.clickable(onClick=onClick),colors=ListItemDefaults.colors(containerColor=Color.Transparent))
}
