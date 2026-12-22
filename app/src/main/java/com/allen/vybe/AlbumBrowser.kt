package com.allen.vybe

import androidx.compose.foundation.clickable
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.allen.vybe.designsystem.*
import com.allen.vybe.domain.*

import kotlinx.coroutines.CancellationException

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumBrowser(vm: MuseViewModel, term: String, more: (Track) -> Unit, dismiss: () -> Unit) {
    val resultsState = rememberLazyListState()
    val busy by vm.busy.collectAsStateWithLifecycle()
    var results by remember(term) { mutableStateOf(emptyList<AlbumPlaylist>()) }
    var selectedId by rememberSaveable(term) { mutableStateOf<String?>(null) }
    val selected = results.firstOrNull { it.id == selectedId }
    var songs by remember(term) { mutableStateOf(emptyList<Track>()) }
    var loading by remember { mutableStateOf(true) }
    var failure by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(term, selected, retry) {
        loading = true
        failure = null
        songs = emptyList()
        try {
            val album = selected
            if (album != null) songs = vm.albumTracks(album.id)
            else if (results.isEmpty()) results = vm.albums(term)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = (e as? com.allen.vybe.catalog.YouTubeException)?.message ?: "Could not load this collection."
        } finally {
            loading = false
        }
    }
    if (selected != null) {
        val back = { selectedId = null }
        BackHandler { back() }
        var query by rememberSaveable(selected.id) { mutableStateOf("") }
        val visible = remember(songs, query) {
            songs.filter { it.title.contains(query, true) || it.artist.contains(query, true) }
        }
        val playable = remember(visible) { visible.any { it.available } }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    PageTitle("Album", back = back, action = {
                        ActionIcon(Icons.AutoMirrored.Rounded.QueueMusic, "Add to queue", enabled = playable) {
                            vm.music.enqueueAll(visible)
                        }
                    })
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        selected.artwork?.let {
                            RemoteArtwork(it, selected.title, Modifier.size(96.dp).clip(RoundedCornerShape(14.dp)), 320)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(selected.title, style = MaterialTheme.typography.titleLarge)
                            Text(selected.publisher, color = Muted)
                            if (!loading && failure == null) Text(songCount(songs.size), color = Muted)
                        }
                    }
                }
                when {
                    loading -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    failure != null -> item {
                        Text(failure.orEmpty())
                        TextButton(onClick = { retry++ }) { Text("Retry") }
                    }
                    songs.isEmpty() -> item { Text("This album has no tracks.") }
                    else -> {
                        item {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(onClick = { vm.play(visible, stopAtEnd = true) }, modifier = Modifier.weight(1f), enabled = playable) {
                                    Icon(Icons.Rounded.PlayArrow, null)
                                    Text("Play all")
                                }
                                FilledTonalButton(onClick = { vm.play(visible, shuffle = true, stopAtEnd = true) }, modifier = Modifier.weight(1f), enabled = playable) {
                                    Icon(Icons.Rounded.Shuffle, null)
                                    Text("Shuffle")
                                }
                            }
                            TextButton(enabled = !busy && songs.any { it.available }, onClick = {
                                vm.saveAlbum(selected, songs)
                                dismiss()
                            }) { Text("Save to YouTube") }
                            OutlinedTextField(query, { query = it.take(150) }, Modifier.fillMaxWidth(),
                                singleLine = true, placeholder = { Text("Find in album") },
                                leadingIcon = { Icon(Icons.Rounded.Search, null) })
                        }
                        if (visible.isEmpty()) item { Text("No matching songs", color = Muted) }
                        itemsIndexed(visible, key = { index, track -> track.itemId ?: "track-$index" },
                            contentType = { _, _ -> "song" }) { index, track ->
                            SavedTrackRow(vm, track, { vm.play(visible, index, stopAtEnd = true) }, { more(track) })
                        }
                    }
                }
            }
        }
        return
    }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(.85f), state = resultsState, contentPadding = PaddingValues(18.dp)) {
            item { SectionTitle(term, "Album playlists on YouTube, including fan collections") }
            when {
                loading -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                failure != null -> item {
                    Text(failure.orEmpty())
                    TextButton(onClick = { retry++ }) { Text("Retry") }
                }
                results.isEmpty() -> item { Text("No playlists found. Try the artist and album title.") }
                else -> items(results, key = { it.id }, contentType = { "album" }) { album ->
                    ListItem(headlineContent = { Text(album.title, maxLines = 2) },
                        supportingContent = { Text(album.publisher) },
                        leadingContent = {
                            album.artwork?.let { RemoteArtwork(it, album.title, Modifier.size(64.dp).clip(RoundedCornerShape(12.dp)), 160) }
                        }, modifier = Modifier.clickable { selectedId = album.id })
                }
            }
        }
    }
}
