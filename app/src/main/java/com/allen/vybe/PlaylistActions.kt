package com.allen.vybe

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.allen.vybe.designsystem.*
import com.allen.vybe.domain.*

@Composable
fun PlaylistOverflow(vm: MuseViewModel,playlist: MusicPlaylist,edit: ()->Unit,delete: ()->Unit) {
    var expanded by remember{mutableStateOf(false)}
    val busy by vm.busy.collectAsStateWithLifecycle()
    val context=LocalContext.current
    Box {
        ActionIcon(Icons.Rounded.MoreVert,"Options for ${playlist.title}"){expanded=true}
        DropdownMenu(expanded,{expanded=false}) {
            fun choose(action: ()->Unit){expanded=false;action()}
            DropdownMenuItem(text={Text("Edit playlist details")},onClick={choose(edit)},enabled=!busy)
            DropdownMenuItem(text={Text("Add playlist to queue")},onClick={choose{vm.queuePlaylist(playlist)}},enabled=!busy)
            DropdownMenuItem(text={Text("Make a private YouTube copy")},onClick={choose{vm.duplicate(playlist)}},enabled=!busy)
            DropdownMenuItem(text={Text("Share playlist")},onClick={choose{vm.sharePlaylist(playlist){text->runCatching{context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,text),"Share playlist"))}.onFailure{vm.notify("No app can share this playlist.")}}}},enabled=!busy)
            HorizontalDivider()
            DropdownMenuItem(text={Text("Delete playlist",color=MaterialTheme.colorScheme.error)},onClick={choose(delete)},enabled=!busy)
        }
    }
}

@Composable
fun EditPlaylistDialog(vm: MuseViewModel,playlist: MusicPlaylist,dismiss: ()->Unit) {
    var name by rememberSaveable(playlist.id){mutableStateOf(playlist.title)}
    var description by rememberSaveable(playlist.id){mutableStateOf(playlist.description)}
    var error by remember{mutableStateOf<String?>(null)}
    val busy by vm.busy.collectAsStateWithLifecycle()
    AlertDialog(onDismissRequest={if(!busy)dismiss()},title={Text("Edit playlist")},text={Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(name,{name=it.take(150)},label={Text("Playlist name")},singleLine=true,enabled=!busy)
        OutlinedTextField(description,{description=it.take(5000)},label={Text("Description")},minLines=2,maxLines=4,enabled=!busy)
        if(playlist.cloud)Text("Changes are saved to your YouTube account.",style=MaterialTheme.typography.bodySmall,color=Muted)
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
    }},confirmButton={Button(onClick={error=null;vm.edit(playlist,name.trim(),description.trim(),dismiss,{error=it})},enabled=name.isNotBlank()&&!busy){Text("Save")}},dismissButton={TextButton(onClick=dismiss,enabled=!busy){Text("Cancel")}})
}

@Composable
fun DeletePlaylistDialog(vm: MuseViewModel,playlist: MusicPlaylist,dismiss: ()->Unit,deleted: ()->Unit={}) {
    val busy by vm.busy.collectAsStateWithLifecycle()
    var error by remember{mutableStateOf<String?>(null)}
    AlertDialog(onDismissRequest={if(!busy)dismiss()},title={Text("Delete this playlist?")},text={Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Text("Delete ${playlist.title} from your YouTube account? This cannot be undone.")
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
    }},confirmButton={TextButton(onClick={error=null;vm.delete(playlist,{dismiss();deleted()},{error=it})},enabled=!busy){Text("Delete",color=MaterialTheme.colorScheme.error)}},dismissButton={TextButton(onClick=dismiss,enabled=!busy){Text("Cancel")}})
}

// Share two lifecycle subscriptions across the list. Only rows whose flags change redraw.
internal class TrackFlags(val likes: State<Set<String>>, val current: State<String?>)
internal val LocalTrackFlags = staticCompositionLocalOf<TrackFlags?> { null }

@Composable
fun SavedTrackRow(vm: MuseViewModel,track: Track,play: ()->Unit,more: ()->Unit) {
    val flags = LocalTrackFlags.current
    val liked = if (flags == null) track.id in vm.favourites.collectAsStateWithLifecycle().value
        else remember(flags, track.id) { derivedStateOf { track.id in flags.likes.value } }.value
    val active = if (flags == null) track.id == vm.music.currentLibraryId.collectAsStateWithLifecycle().value
        else remember(flags, track.id) { derivedStateOf { track.id == flags.current.value } }.value
    TrackRow(track,play,more,if(track.available)({vm.like(track)})else null,liked,active)
}
