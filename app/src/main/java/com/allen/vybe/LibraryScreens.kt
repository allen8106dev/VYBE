package com.allen.vybe

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.allen.vybe.designsystem.*
import com.allen.vybe.domain.*

@Composable
fun SearchScreen(vm: MuseViewModel,play: (Track)->Unit,add: (Track)->Unit,openChannel: (String)->Unit,onAccount: ()->Unit,onVoice: ()->Unit={}) {
    val state by vm.search.collectAsStateWithLifecycle()
    val recent by vm.recentSearches.collectAsStateWithLifecycle()
    val account by vm.account.collectAsStateWithLifecycle()
    var query by remember(state.query) {mutableStateOf(state.query)}
    var filter by rememberSaveable {mutableStateOf("Songs")}
    var searchFocused by remember {mutableStateOf(false)}
    var albumQuery by rememberSaveable { mutableStateOf<String?>(null) }
    albumQuery?.let { AlbumBrowser(vm, it) { albumQuery = null } }
    fun submit(){vm.search(query)}
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        item {PageTitle("Search","A song, an artist, a whole new mood.")}
        item {
            OutlinedTextField(query,{value->query=value.take(200);vm.searchAsYouType(query)},Modifier.fillMaxWidth().onFocusChanged{searchFocused=it.isFocused},shape=RoundedCornerShape(18.dp),placeholder={Text("Search songs or artists")},leadingIcon={Icon(Icons.Rounded.Search,null)},trailingIcon={Row {
                ActionIcon(Icons.Rounded.Mic,"Find and play a song by voice",click=onVoice)
                ActionIcon(Icons.AutoMirrored.Rounded.ArrowForward,"Submit search",enabled=query.isNotBlank(),click=::submit)
            }},singleLine=true,keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),keyboardActions=KeyboardActions(onSearch={submit()}))
            if (account.connected && query.isNotBlank()) {
                TextButton(onClick = { albumQuery = query.trim() }) {
                    Icon(Icons.Rounded.Album, null)
                    Text("Find album playlists", Modifier.padding(start = 8.dp))
                }
            }
            if(state.submitted||state.tracks.isNotEmpty()||state.channels.isNotEmpty())Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){listOf("Songs","Channels").forEach {name->FilterChip(filter==name,{filter=name},label={Text(name)})}}
        }
        if(!account.connected)item {
            Card(onClick=onAccount,colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.primaryContainer)) {Column(Modifier.fillMaxWidth().padding(20.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){Text("Connect YouTube to search",fontWeight=FontWeight.Bold);Text("Choose your Google account, allow access, and search for songs and artists.",color=Muted);Text("Choose Google account",color=MaterialTheme.colorScheme.primary)}}
        }
        if(searchFocused&&query.isBlank()&&recent.isNotEmpty()) {
            item{SectionTitle("Recent searches")}
            items(recent,key={"recent-${it.id}"},contentType={"recent-song"}){track->
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)){SavedTrackRow(vm,track,{play(track)},{add(track)})}
                    ActionIcon(Icons.Rounded.Close,"Remove ${track.title} from recent searches"){vm.removeRecentSearch(track.id)}
                }
            }
            item{TextButton(onClick=vm::clearRecentSearches,modifier=Modifier.fillMaxWidth()){Text("Clear recents")}}
        }
        if(!state.submitted&&query.trim().length==1)item{Text("Type one more character to see results.",Modifier.padding(vertical=8.dp),color=Muted)}
        if(state.loading)item{LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical=12.dp))}
        state.error?.let {error->item{EmptyState("Couldn't search",error,Icons.Rounded.CloudOff);TextButton(onClick=::submit){Text("Try again")}}}
        if(state.submitted&&!state.loading&&state.error==null&&state.tracks.isEmpty()&&state.channels.isEmpty())item{EmptyState("No songs found","Try another title or artist.",Icons.Rounded.Search)}
        if(!state.submitted&&account.connected&&query.trim().length>=2&&!state.loading&&state.error==null&&state.tracks.isEmpty()&&state.channels.isEmpty())item{EmptyState("No matches yet","Try another title or artist.",Icons.Rounded.Search)}
        if(filter=="Songs")items(state.tracks,key={it.id},contentType={"song"}){track->SavedTrackRow(vm,track,{play(track)},{add(track)})}
        if(filter=="Channels")items(state.channels,key={it.id},contentType={"channel"}){channel->ListItem(headlineContent={Text(channel.title)},supportingContent={Text("View channel on YouTube")},leadingContent={Icon(Icons.Rounded.AccountCircle,null)},modifier=Modifier.clickable{openChannel(channel.id)},colors=ListItemDefaults.colors(containerColor=Color.Transparent))}
        if(state.next!=null)item{OutlinedButton(onClick={vm.search(state.query,more=true)},enabled=!state.loading,modifier=Modifier.fillMaxWidth()){Text("More results")}}
    }
}

@Composable
fun LibraryScreen(vm: MuseViewModel,onOpen: (MusicPlaylist)->Unit,onOpenLiked: ()->Unit,onConnect: ()->Unit,onDownloads: (Boolean)->Unit, switchAccount: ()->Unit = onConnect) {
    val pending by vm.pendingCount.collectAsStateWithLifecycle()
    val progress by vm.migrationProgress.collectAsStateWithLifecycle()
    val cloud by vm.cloud.collectAsStateWithLifecycle()
    val liked by vm.likedSongs.collectAsStateWithLifecycle()
    val account by vm.account.collectAsStateWithLifecycle()
    var query by rememberSaveable{mutableStateOf("")}
    var newPlaylist by rememberSaveable{mutableStateOf(false)}
    var addOptions by rememberSaveable{mutableStateOf(false)}
    var editingPlaylist by remember{mutableStateOf<MusicPlaylist?>(null)}
    var deletingPlaylist by remember{mutableStateOf<MusicPlaylist?>(null)}
    var alphabetical by rememberSaveable{mutableStateOf(true)}
    val lists=remember(cloud,query,alphabetical) {
        cloud.filter{it.title.contains(query,true)}.let {
            if(alphabetical)it.sortedBy{p->p.title.lowercase()} else it.sortedByDescending{p->p.title.lowercase()}
        }
    }
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        item {PageTitle("Your library","Keep the songs that stay with you.",action={FilledTonalIconButton(onClick={addOptions=true}){Icon(Icons.Rounded.Add,"Add to your library")}})}
        if (account.connected) item {
            TextButton(onClick = switchAccount, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.AccountCircle, null)
                Text(account.name ?: "Switch Google account", Modifier.weight(1f).padding(horizontal = 10.dp),
                    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Icon(Icons.Rounded.ExpandMore, "Switch Google account")
            }
        }
        item { TextButton(onClick = { onDownloads(false) }) {
            Icon(Icons.Rounded.Download, null)
            Text("Downloads", Modifier.padding(start = 8.dp))
        } }
        if (pending > 0) item {
            Text(progress ?: if (account.connected) "$pending playlists awaiting YouTube verification"
                else "Connect YouTube to move $pending playlists. Originals stay until verified.", color = Muted)
        }
        if(query.isBlank()||"liked songs".contains(query.trim(),true))item{LikedSongsLibraryRow(liked.size,onOpenLiked)}
        item{OutlinedTextField(query,{query=it.take(150)},Modifier.fillMaxWidth().padding(vertical=8.dp),shape=RoundedCornerShape(18.dp),placeholder={Text("Search your library")},leadingIcon={Icon(Icons.Rounded.Search,null)},singleLine=true,trailingIcon={if(query.isNotBlank())ActionIcon(Icons.Rounded.Close,"Clear library search"){query=""}})}
        item {Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text("Your playlists",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold);ActionIcon(Icons.Rounded.Add,"Add to your library"){addOptions=true};ActionIcon(Icons.AutoMirrored.Rounded.Sort,if(alphabetical)"Sort Z to A" else "Sort A to Z"){alphabetical=!alphabetical};if(account.connected)ActionIcon(Icons.Rounded.Refresh,"Refresh YouTube playlists",enabled=!account.loading,click=vm::refreshCloud)}}
        if(lists.isEmpty()&&!account.loading)item{EmptyState(if(query.isBlank())"Make it a playlist" else "No matching playlists",if(query.isBlank())"Create a collection for your favourites, late nights or next road trip." else "Try a different playlist name.",Icons.AutoMirrored.Rounded.QueueMusic);Button(onClick={addOptions=true},modifier=Modifier.fillMaxWidth()){Text("Add to your library")}}
        items(lists,key={"${it.cloud}-${it.id}"},contentType={"playlist"}){playlist->PlaylistRow(playlist,{onOpen(playlist)}){PlaylistOverflow(vm,playlist,{editingPlaylist=playlist},{deletingPlaylist=playlist})}}
        if(account.loading)item{LinearProgressIndicator(Modifier.fillMaxWidth())}
        account.error?.let{error->item{Text(error,color=MaterialTheme.colorScheme.error);TextButton(onClick=vm::refreshCloud){Text("Retry sync")}}}
        if(!account.connected)item{OutlinedCard(onClick=onConnect,modifier=Modifier.fillMaxWidth().padding(top=12.dp)){Row(Modifier.padding(20.dp),verticalAlignment=Alignment.CenterVertically){Icon(Icons.Rounded.CloudQueue,null,tint=MaterialTheme.colorScheme.primary);Column(Modifier.weight(1f).padding(start=14.dp)){Text("Your YouTube playlists",fontWeight=FontWeight.SemiBold);Text("Choose a Google account to bring them here",color=Muted,style=MaterialTheme.typography.bodySmall)}}}}
    }
    editingPlaylist?.let{EditPlaylistDialog(vm,it){editingPlaylist=null}}
    deletingPlaylist?.let{DeletePlaylistDialog(vm,it,{deletingPlaylist=null})}
    if(addOptions)AlertDialog(onDismissRequest={addOptions=false},title={Text("Add to your library")},text={Column {
        TextButton(onClick={addOptions=false;if(account.connected)newPlaylist=true else onConnect()},modifier=Modifier.fillMaxWidth()) {
            Icon(if(account.connected)Icons.Rounded.LibraryAdd else Icons.Rounded.AccountCircle,null)
            Text(if(account.connected)"Create YouTube playlist" else "Connect YouTube to create a playlist",Modifier.padding(start=10.dp))
        }
        TextButton(onClick={addOptions=false;onDownloads(true)},modifier=Modifier.fillMaxWidth()) {
            Icon(Icons.Rounded.FileOpen,null);Text("Import audio from this device",Modifier.padding(start=10.dp))
        }
    }},confirmButton={TextButton(onClick={addOptions=false}){Text("Done")}})
    if(newPlaylist && account.connected)NameDialog("New private YouTube playlist","",{newPlaylist=false}){name->vm.create(name);newPlaylist=false}
}

@Composable
fun LikedSongsLibraryRow(count: Int,open: ()->Unit) {
    Surface(onClick=open,shape=RoundedCornerShape(20.dp),color=MaterialTheme.colorScheme.surfaceVariant,modifier=Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp),verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.size(60.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.primaryContainer),contentAlignment=Alignment.Center) {
                Icon(Icons.Rounded.Favorite,null,Modifier.size(26.dp),tint=MaterialTheme.colorScheme.primary)
            }
            Column(Modifier.weight(1f).padding(horizontal=16.dp)) {
                Text("Liked songs",fontWeight=FontWeight.SemiBold)
                Text("${songCount(count)} saved",style=MaterialTheme.typography.bodySmall,color=Muted)
            }
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,null,tint=Muted)
        }
    }
}

@Composable
fun LikedSongsScreen(vm: MuseViewModel,back: ()->Unit,add: (Track)->Unit) {
    val liked by vm.likedSongs.collectAsStateWithLifecycle()
    var query by rememberSaveable{mutableStateOf("")}
    val songs=remember(liked,query){liked.filter{it.title.contains(query,true)||it.artist.contains(query,true)}}
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        item{PageTitle("Liked songs", "${songCount(liked.size)} saved",back=back)}
        item{OutlinedTextField(query,{query=it.take(150)},Modifier.fillMaxWidth(),shape=RoundedCornerShape(18.dp),placeholder={Text("Find a liked song")},leadingIcon={Icon(Icons.Rounded.Search,null)},singleLine=true,trailingIcon={if(query.isNotBlank())ActionIcon(Icons.Rounded.Close,"Clear liked songs search"){query=""}})}
        if(songs.isNotEmpty())item{Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)){Button(onClick={vm.play(songs)},modifier=Modifier.weight(1f)){Icon(Icons.Rounded.PlayArrow,null);Text("Play all")};FilledTonalButton(onClick={vm.play(songs,shuffle=true)},modifier=Modifier.weight(1f)){Icon(Icons.Rounded.Shuffle,null);Text("Shuffle")}}}
        if(songs.isEmpty())item{EmptyState(if(query.isBlank())"A place for your favourites" else "No matching songs",if(query.isBlank())"Like a song from its menu to save it here." else "Try another title or artist.",Icons.Rounded.FavoriteBorder)}
        itemsIndexed(songs,key={_,track->track.id},contentType={_,_->"song"}){index,track->SavedTrackRow(vm,track,{vm.play(songs,index)},{add(track)})}
    }
}

@Composable
fun PlaylistRow(playlist: MusicPlaylist,open: ()->Unit,options: (@Composable ()->Unit)?=null) {
    Surface(onClick=open,shape=RoundedCornerShape(20.dp),color=MaterialTheme.colorScheme.surface,modifier=Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp),verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.size(64.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.primaryContainer),contentAlignment=Alignment.Center){Icon(Icons.AutoMirrored.Rounded.QueueMusic,null,Modifier.size(28.dp),tint=MaterialTheme.colorScheme.primary)}
            Column(Modifier.weight(1f).padding(horizontal=16.dp)){Text(playlist.title,fontWeight=FontWeight.SemiBold,maxLines=2);Text("${songCount(playlist.count)} · YouTube account",style=MaterialTheme.typography.bodySmall,color=Muted)}
            if(options!=null)options() else Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,null,tint=Muted)
        }
    }
}

@Composable
fun PlaylistScreen(vm: MuseViewModel,back: ()->Unit,play: (List<Track>,Int,Boolean)->Unit,add: (Track)->Unit,addSongs: ()->Unit={}) {
    val state by vm.selected.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    var details by rememberSaveable{mutableStateOf(false)}
    var delete by rememberSaveable{mutableStateOf(false)}
    var editing by rememberSaveable{mutableStateOf(false)}
    var query by rememberSaveable{mutableStateOf("")}
    var sort by rememberSaveable{mutableStateOf("Custom order")}
    var sortMenu by remember{mutableStateOf(false)}
    val playlist=state.playlist
    val songs=remember(state.tracks,query,sort) {
        val found=state.tracks.filter{it.title.contains(query,true)||it.artist.contains(query,true)}
        when(sort){"Title"->found.sortedBy{it.title.lowercase()};"Artist"->found.sortedBy{it.artist.lowercase()};else->found}
    }
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        item{PageTitle("Playlist",back=back,action={if(playlist!=null)PlaylistOverflow(vm,playlist,{details=true},{delete=true},{editing=!editing;query="";sort="Custom order"},addSongs)})}
        if(playlist==null)item{if(state.loading)LinearProgressIndicator(Modifier.fillMaxWidth())else EmptyState("Playlist unavailable",state.error?:"Refresh your library and try again.")}
        else {
            item {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.primaryContainer).padding(24.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.QueueMusic,null,Modifier.size(48.dp),tint=MaterialTheme.colorScheme.primary)
                    Text(playlist.title,style=MaterialTheme.typography.headlineLarge,fontWeight=FontWeight.Bold)
                    Text("${songCount(state.tracks.size)} - YouTube account",color=Muted)
                    val localCount = state.tracks.count { it.source == com.allen.vybe.domain.Source.DEVICE }
                    if (localCount > 0) Text("On this device only ? $localCount imported", color = Muted)
                    if(playlist.description.isNotBlank())Text(playlist.description,color=Muted,maxLines=3)
                    Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                        Button(onClick={play(songs,0,false)},enabled=songs.any{it.available}){Icon(Icons.Rounded.PlayArrow,null);Text("Play all")}
                        FilledTonalButton(onClick={play(songs,0,true)},enabled=songs.any{it.available}){Icon(Icons.Rounded.Shuffle,null);Text("Shuffle")}
                    }
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    TextButton(onClick=addSongs){Icon(Icons.Rounded.Add,null);Text("Add songs")}
                    TextButton(onClick={editing=!editing;query="";sort="Custom order"},enabled=!busy){Icon(if(editing)Icons.Rounded.Check else Icons.Rounded.Edit,null);Text(if(editing)"Done editing" else "Edit songs")}
                }
                if(editing)Text("Use the arrows to change order, or remove a song. Playback keeps going.",style=MaterialTheme.typography.bodySmall,color=Muted)
                else OutlinedTextField(query,{query=it.take(200)},Modifier.fillMaxWidth(),shape=RoundedCornerShape(18.dp),placeholder={Text("Find in playlist")},leadingIcon={Icon(Icons.Rounded.Search,null)},singleLine=true,trailingIcon={if(query.isNotBlank())ActionIcon(Icons.Rounded.Close,"Clear playlist search"){query=""}})
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
                    Box {
                        TextButton(onClick={sortMenu=true},enabled=!editing){Icon(Icons.AutoMirrored.Rounded.Sort,null);Text(sort)}
                        DropdownMenu(sortMenu,{sortMenu=false}){listOf("Custom order","Title","Artist").forEach{label->DropdownMenuItem(text={Text(label)},onClick={sort=label;sortMenu=false})}}
                    }
                    ActionIcon(Icons.Rounded.Refresh,"Refresh playlist songs",enabled=!busy&&!state.loading){vm.select(playlist.id)}
                }
                if(state.loading||busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            state.error?.let{item{EmptyState("Couldn't load songs",it,Icons.Rounded.CloudOff)}}
            if(!state.loading&&state.error==null&&state.tracks.isEmpty())item{EmptyState("Your mix starts here","Add songs from Search using their song menu.")}
            else if(songs.isEmpty()&&query.isNotBlank())item{EmptyState("No matching songs","Try another title or artist.",Icons.Rounded.Search)}
            itemsIndexed(songs,key={_,t->t.itemId?:t.id},contentType={_,_->"song"}){index,track->
                Column {
                    SavedTrackRow(vm,track,{play(songs,index,false)},{add(track)})
                    if(editing)Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){ActionIcon(Icons.Rounded.KeyboardArrowUp,"Move ${track.title} up",enabled=index>0&&!busy){vm.move(playlist,track,index-1)};ActionIcon(Icons.Rounded.KeyboardArrowDown,"Move ${track.title} down",enabled=index<songs.lastIndex&&!busy){vm.move(playlist,track,index+1)};ActionIcon(Icons.Rounded.RemoveCircleOutline,"Remove ${track.title}",enabled=!busy){vm.remove(playlist,track)}}
                }
            }
        }
    }
    if(details&&playlist!=null)EditPlaylistDialog(vm,playlist){details=false}
    if(delete&&playlist!=null)DeletePlaylistDialog(vm,playlist,{delete=false},back)
}

@Composable
fun NameDialog(title: String,initial: String,dismiss: ()->Unit,save: (String)->Unit) {
    var name by rememberSaveable{mutableStateOf(initial)}
    AlertDialog(onDismissRequest=dismiss,title={Text(title)},text={OutlinedTextField(name,{name=it.take(150)},label={Text("Playlist name")},singleLine=true)},confirmButton={Button(onClick={save(name.trim())},enabled=name.isNotBlank()){Text("Save")}},dismissButton={TextButton(onClick=dismiss){Text("Cancel")}})
}

@Composable
fun AddToPlaylistDialog(vm: MuseViewModel, track: Track, onDismiss: () -> Unit) {
    val account by vm.account.collectAsStateWithLifecycle()
    val cloud by vm.cloud.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    var creating by remember { mutableStateOf(false) }
    if (creating && account.connected) {
        NameDialog("New private YouTube playlist", "", { creating = false }) {
            vm.createAndAdd(it, track)
            onDismiss()
        }
        return
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Add to playlist") }, text = {
        if (!account.connected) Text("Connect YouTube in Settings to save playlists.")
        else LazyColumn(Modifier.heightIn(max = 360.dp)) {
            if (track.source == com.allen.vybe.domain.Source.DEVICE) item {
                Text("This file will play in the playlist on this device only.", color = Muted)
            }
            item {
                TextButton(onClick = { creating = true }, enabled = !busy) {
                    Icon(Icons.Rounded.Add, null)
                    Text("New YouTube playlist")
                }
            }
            items(cloud, key = { it.id }) { playlist ->
                TextButton(onClick = { vm.add(playlist, track); onDismiss() }, enabled = !busy) {
                    Text(playlist.title, Modifier.fillMaxWidth())
                }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } })
}
