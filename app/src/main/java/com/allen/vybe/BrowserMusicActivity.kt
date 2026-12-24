package com.allen.vybe

import android.content.*
import android.os.*
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.allen.vybe.browser.*
import com.allen.vybe.designsystem.*
import com.allen.vybe.lyrics.*
import com.allen.vybe.ui.theme.RiffPlumTheme
import kotlinx.coroutines.*

/** Native music-player surface around the same independently tested browser engine. */
class BrowserMusicActivity : ComponentActivity() {
    private var engine by mutableStateOf<BrowserPlaybackService?>(null)
    private var initialQueue: ArrayList<String>? = null
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            engine = (binder as BrowserPlaybackService.LocalBinder).service.also { service ->
                service.playerActivity(BrowserMusicActivity::class.java)
                initialQueue?.let { service.load(it, intent.getIntExtra("index", 0), intent.getStringArrayListExtra("titles").orEmpty(), intent.getStringArrayListExtra("artists").orEmpty(), intent.getStringArrayListExtra("artistImages").orEmpty()) }
                initialQueue = null
            }
        }
        override fun onServiceDisconnected(name: ComponentName) { engine = null }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if(savedInstanceState == null) initialQueue = intent.getStringArrayListExtra("queue")
        val target = Intent(this, BrowserPlaybackService::class.java)
        startForegroundService(target); bindService(target, connection, BIND_AUTO_CREATE)
        setContent { RiffPlumTheme { Box(Modifier.fillMaxSize()) { BrowserEngineHost(engine); ConnectedBrowserPlayerScreen(engine, ::finish) } } }
    }
    override fun onDestroy() { unbindService(connection); super.onDestroy() }
}

/** One retained browser attachment, independent of the native navigation destination. */
@Composable
fun BrowserEngineHost(engine: BrowserPlaybackService?) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val frame = remember(context) { FrameLayout(context).apply { clipChildren = true } }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(engine, owner, frame) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if(event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && frame.windowToken != null && engine?.ownsHost(frame) == false) engine.attach(frame, context, interactive = false)
            if(event == androidx.lifecycle.Lifecycle.Event.ON_START || event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) engine?.hostVisible(frame, true)
            if(event == androidx.lifecycle.Lifecycle.Event.ON_STOP) engine?.hostVisible(frame, false)
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); engine?.detach(frame) }
    }
    AndroidView(factory = { frame }, update = { container ->
        engine?.let { service ->
            if(!service.ownsHost(container)) service.attach(container, context, interactive = false)
            service.hostVisible(container, owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))
        }
    }, onRelease = { container -> engine?.detach(container) }, modifier = Modifier.size(1.dp).clip(androidx.compose.ui.graphics.RectangleShape))
}

@Composable
fun BrowserPlayerScreen(engine: BrowserPlaybackService?, player: BrowserPlayerState, onBack: () -> Unit, onMore: ((com.allen.vybe.domain.Track)->Unit)? = null, openQueue: (()->Unit)? = null,liked: Boolean=false,onLike: (()->Unit)?=null,onAddToPlaylist: (()->Unit)?=null,liveProgress: Boolean=false,reducedMotion: Boolean=false,onVoice: (() -> Unit)? = null) {
    val context = androidx.compose.ui.platform.LocalContext.current
    fun lyricsFile(id: String) = java.io.File(context.filesDir, "lyrics-${id.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,32}")) } ?: "unknown"}.lrc")
        var showQueue by remember { mutableStateOf(false) }
        var showDetails by remember { mutableStateOf(false) }
        var showTimer by remember { mutableStateOf(false) }
        var showLyrics by rememberSaveable { mutableStateOf(false) }
        var artworkSlideDirection by remember { mutableIntStateOf(-1) }
        var lines by remember(player.videoId) { mutableStateOf<List<LyricLine>>(emptyList()) }
        var lyricError by remember { mutableStateOf<String?>(null) }
        var plainLyrics by remember(player.videoId) { mutableStateOf("") }
        var lyricSource by remember(player.videoId) { mutableStateOf("Looking up lyrics...") }
        LaunchedEffect(player.videoId, player.title, player.artist, player.duration / 1000) {
            lines = emptyList(); plainLyrics = ""; lyricError = null
            val local = withContext(Dispatchers.IO) { runCatching { lyricsFile(player.videoId).takeIf { it.exists() }?.readText()?.let(LrcLyrics::parse).orEmpty() }.getOrDefault(emptyList()) }
            if(local.isNotEmpty()) { lines = local; lyricSource = "Saved lyrics" }
            else if(!player.videoId.startsWith("offline:") && player.videoId != "fixture" && player.duration > 0) {
                lyricSource = "Looking up lyrics..."; delay(1500)
                try {
                    val result = AutomaticLyrics.find(player.title, player.artist, player.duration)
                    lines = result.lines; plainLyrics = result.plain; lyricSource = result.message
                } catch(cancelled: CancellationException) { throw cancelled }
                catch(_: Exception) { lyricSource = "Unable to load lyrics. Check your connection." }
            }
        }
        val swipeThreshold = with(androidx.compose.ui.platform.LocalDensity.current) { 64.dp.toPx() }
        Surface(Modifier.fillMaxSize()) {
            LazyColumn(
                Modifier.fillMaxSize()
                    .background(Brush.verticalGradient(listOf(Color(0xFF2B123A), Color(0xFF0F0622), Color(0xFF0F0622))))
                    .safeDrawingPadding(),
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ActionIcon(Icons.Rounded.KeyboardArrowDown, "Back to library") { onBack() }
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("NOW PLAYING", style = MaterialTheme.typography.labelSmall, color = Muted)
                            Text("RiffPlum", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.secondary)
                        }
                        ActionIcon(Icons.Rounded.MoreHoriz, "Song options") { val song=player.songs.getOrNull(player.index);if(song!=null&&onMore!=null)onMore(song.track()) else showDetails=true }
                    }
                }
                item {
                    AnimatedContent(
                        targetState = player.videoId,
                        transitionSpec = {
                            if(reducedMotion) return@AnimatedContent (fadeIn(tween(0)) togetherWith fadeOut(tween(0))).using(null)
                            val enterFrom = { width: Int -> if(artworkSlideDirection < 0) width else -width }
                            val exitTo = { width: Int -> if(artworkSlideDirection < 0) -width else width }
                            ((slideInHorizontally(tween(260, easing=FastOutSlowInEasing), enterFrom)+fadeIn(tween(180))) togetherWith
                                (slideOutHorizontally(tween(260, easing=FastOutSlowInEasing), exitTo)+fadeOut(tween(180)))).using(null)
                        },
                        label = "song artwork"
                    ) { videoId ->
                        RemoteArtwork(
                            youtubeArtwork(videoId),
                            "Song artwork. Swipe left for the next song or right for the previous song.",
                            Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(22.dp))
                                .pointerInput(player.videoId, player.index, player.count, player.repeat, player.canNext) {
                                    var horizontalDrag = 0f
                                    detectHorizontalDragGestures(
                                        onHorizontalDrag = { change, dragAmount ->
                                            horizontalDrag += dragAmount
                                            change.consume()
                                        },
                                        onDragEnd = {
                                            when {
                                                horizontalDrag <= -swipeThreshold && player.canNext -> {
                                                    artworkSlideDirection = -1
                                                    engine?.command("next")
                                                }
                                                horizontalDrag >= swipeThreshold -> {
                                                    val previousIndex = when {
                                                        player.index > 0 -> player.index - 1
                                                        player.repeat == 1 && player.count > 1 -> player.count - 1
                                                        else -> null
                                                    }
                                                    previousIndex?.let {
                                                        artworkSlideDirection = 1
                                                        engine?.select(it)
                                                    }
                                                }
                                            }
                                            horizontalDrag = 0f
                                        },
                                        onDragCancel = { horizontalDrag = 0f }
                                    )
                                }
                        )
                    }
                }
                item {
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        Text(player.title,modifier=Modifier.weight(1f),style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold,maxLines=2,overflow=TextOverflow.Ellipsis)
                        if(onLike!=null)ActionIcon(if(liked)Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,if(liked)"Remove current song from Liked songs" else "Like current song",tint=if(liked)MaterialTheme.colorScheme.primary else Muted,click=onLike)
                        if(onAddToPlaylist!=null)ActionIcon(Icons.AutoMirrored.Rounded.PlaylistAdd,"Add current song to playlist",click=onAddToPlaylist)
                    }
                    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        RemoteArtwork(player.artistImage, "Artist channel image", Modifier.size(32.dp).clip(androidx.compose.foundation.shape.CircleShape), targetPixels = 96)
                        Text(player.artist.ifBlank { "YouTube" }, color = Muted, modifier = Modifier.padding(start = 10.dp))
                    }
                    PlayerTimeline(engine, player, liveProgress)
                    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
                        ActionIcon(Icons.Rounded.Shuffle, if(player.shuffle)"Disable shuffle" else "Enable shuffle",tint=if(player.shuffle)MaterialTheme.colorScheme.primary else Muted) { engine?.command("shuffle") }
                        ActionIcon(Icons.Rounded.SkipPrevious, "Previous YouTube track") { artworkSlideDirection=1;engine?.command("previous") }
                        FilledIconButton(onClick = { engine?.command(if(player.playing) "pause" else "play") }, modifier = Modifier.size(72.dp)) {
                            Icon(if(player.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if(player.playing) "Pause browser playback" else "Play browser playback", Modifier.size(38.dp))
                        }
                        ActionIcon(Icons.Rounded.SkipNext, "Next YouTube track", enabled = player.canNext) { artworkSlideDirection=-1;engine?.command("next") }
                        ActionIcon(if(player.repeat==2)Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,"Repeat mode: ${when(player.repeat){1->"all";2->"one";else->"off"}}",tint=if(player.repeat!=0)MaterialTheme.colorScheme.primary else Muted) { engine?.command("repeat") }
                    }
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                        ActionIcon(Icons.AutoMirrored.Rounded.QueueMusic,"Open queue, ${player.count} songs"){if(openQueue!=null)openQueue() else showQueue=true}
                        if (onVoice != null) ActionIcon(Icons.Rounded.Mic, "Voice assistant", click = onVoice)
                        ActionIcon(Icons.Rounded.Bedtime,if(player.sleepUntil>0)"Sleep timer on" else "Sleep timer",tint=if(player.sleepUntil>0)MaterialTheme.colorScheme.primary else Muted){showTimer=true}
                    }
                    player.error?.let { Text(it,color=MaterialTheme.colorScheme.error);TextButton(onClick={engine?.command("play")}){Text("Try playback again")} }
                }
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                                Text("Lyrics",Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                ActionIcon(Icons.Rounded.Fullscreen,"Open full-screen lyrics"){showLyrics=true}
                            }
                            if(lines.isEmpty()) Text(plainLyrics.ifBlank { lyricSource }, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            else {
                                LyricPreview(lines, player, liveProgress)
                            }
                            if(lines.isNotEmpty() || plainLyrics.isNotBlank()) Text(lyricSource, style = MaterialTheme.typography.labelSmall)
                            lyricError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        }
        if(showQueue) AlertDialog(onDismissRequest = { showQueue = false }, title = { Text("Up next") }, text = {
            LazyColumn(Modifier.heightIn(max = 400.dp)) { itemsIndexed(player.queue) { n, title ->
                TextButton(onClick = { engine?.select(n); showQueue = false }, modifier = Modifier.fillMaxWidth()) { Text(title, color = if(n == player.index) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, maxLines = 2) }
            } }
        }, confirmButton = { TextButton(onClick = { showQueue = false }) { Text("Done") } })
        if(showDetails) AlertDialog(onDismissRequest = { showDetails = false }, title = { Text("Playback details") }, text = {
            val details = if(liveProgress) BrowserPlaybackService.state.collectAsStateWithLifecycle().value.status else player.status
            Text(details)
        }, confirmButton = { TextButton(onClick = { showDetails = false }) { Text("Done") } })
        if(showTimer)SleepTimerDialog(player.sleepUntil,{showTimer=false}){engine?.sleep(it);showTimer=false}
        if(showLyrics)LiveFullScreenLyrics(player,lines,plainLyrics,lyricSource,liveProgress){showLyrics=false}
}

@Composable
fun FullScreenLyrics(title: String,artist: String,lines: List<LyricLine>,plain: String,source: String,position: Long,dismiss: ()->Unit) {
    val paragraphs=remember(plain){plain.lines()}
    val active=remember(lines,position){lines.indexOfLast { it.at<=position }}
    Dialog(onDismissRequest=dismiss,properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
        Surface(Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal=24.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(vertical=16.dp)) {
                        Text(title,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold,maxLines=2,overflow=TextOverflow.Ellipsis)
                        Text(artist,color=Muted,maxLines=1,overflow=TextOverflow.Ellipsis)
                    }
                    ActionIcon(Icons.Rounded.Close,"Close full-screen lyrics",click=dismiss)
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(22.dp),contentPadding=PaddingValues(vertical=24.dp)) {
                    if(lines.isNotEmpty())itemsIndexed(lines) { index,line ->
                        Text(line.text,style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.SemiBold,color=if(index==active)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    } else if(plain.isNotBlank())items(paragraphs){Text(it,style=MaterialTheme.typography.headlineSmall)}
                    else item{Text(source,color=Muted)}
                    if(lines.isNotEmpty()||plain.isNotBlank())item{Text(source,color=Muted,style=MaterialTheme.typography.bodySmall)}
                }
            }
        }
    }
}


@Composable
fun ConnectedBrowserPlayerScreen(engine: BrowserPlaybackService?, onBack: () -> Unit, onMore: ((com.allen.vybe.domain.Track)->Unit)? = null, openQueue: (()->Unit)? = null,vm: MuseViewModel?=null,addToPlaylist: ((com.allen.vybe.domain.Track)->Unit)?=null, onVoice: (() -> Unit)? = null) {
    val player by BrowserPlaybackService.presentation.collectAsStateWithLifecycle(initialValue = BrowserPlaybackService.latest.presentation())
    val reducedMotion = vm?.reducedMotion?.collectAsStateWithLifecycle()?.value ?: false
    val likes=vm?.favourites?.collectAsStateWithLifecycle()?.value.orEmpty()
    val song=player.songs.getOrNull(player.index)?.let { vm?.music?.libraryTrack(it) ?: it.track() }
    BrowserPlayerScreen(engine,player,onBack,if (song == null || onMore == null) null else { _ -> onMore(song) },openQueue,song?.id in likes,if(vm!=null&&song!=null)({vm.like(song)})else null,if(addToPlaylist!=null&&song!=null)({addToPlaylist(song)})else null,liveProgress=true,reducedMotion=reducedMotion,onVoice=onVoice)
}

@Composable
fun ConnectedBrowserMiniPlayer(open: () -> Unit, control: (String) -> Unit,vm: MuseViewModel?=null) {
    val player by BrowserPlaybackService.presentation.collectAsStateWithLifecycle(initialValue = BrowserPlaybackService.latest.presentation())
    val likes=vm?.favourites?.collectAsStateWithLifecycle()?.value.orEmpty()
    val song=player.songs.getOrNull(player.index)?.let { vm?.music?.libraryTrack(it) ?: it.track() }
    BrowserMiniPlayer(player,open,control,song?.id in likes,if(vm!=null&&song!=null)({vm.like(song)})else null,liveProgress=true)
}

@Composable
fun BrowserMiniPlayer(state: BrowserPlayerState, open: () -> Unit, control: (String) -> Unit,liked: Boolean=false,onLike: (()->Unit)?=null,liveProgress: Boolean=false) {
    Surface(onClick = open, color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
        Column {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                RemoteArtwork(youtubeArtwork(state.videoId), "Mini-player song artwork", Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)), targetPixels = 128)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(state.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                    Text(state.artist.ifBlank { "YouTube" }, color = Muted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if(onLike!=null)ActionIcon(if(liked)Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,if(liked)"Unlike mini-player song" else "Like mini-player song",tint=if(liked)MaterialTheme.colorScheme.primary else Muted,click=onLike)
                ActionIcon(if(state.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if(state.playing) "Pause YouTube" else "Play YouTube") { control(if(state.playing) "pause" else "play") }
                ActionIcon(Icons.Rounded.SkipNext, "Next YouTube song", enabled = state.canNext) { control("next") }
            }
            MiniPlayerProgress(state, liveProgress)
        }
    }
}
