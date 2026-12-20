package com.allen.vybe

import androidx.compose.foundation.clickable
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
fun AlbumBrowser(vm: MuseViewModel, term: String, dismiss: () -> Unit) {
    val liked by vm.favourites.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    var results by remember(term) { mutableStateOf(emptyList<AlbumPlaylist>()) }
    var selected by remember(term) { mutableStateOf<AlbumPlaylist?>(null) }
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
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(.85f), contentPadding = PaddingValues(18.dp)) {
            item(key = "heading") {
                if (selected != null) TextButton(onClick = { selected = null }) { Text("All results") }
                SectionTitle(selected?.title ?: term, selected?.publisher ?: "Album playlists on YouTube, including fan collections")
            }
            when {
                loading -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                failure != null -> item {
                    Text(failure.orEmpty())
                    TextButton(onClick = { retry++ }) { Text("Retry") }
                }
                selected == null -> {
                    if (results.isEmpty()) item { Text("No playlists found. Try the artist and album title.") }
                    items(results, key = { it.id }) { album ->
                        ListItem(headlineContent = { Text(album.title, maxLines = 2) },
                            supportingContent = { Text(album.publisher) },
                            leadingContent = {
                                album.artwork?.let { RemoteArtwork(it, album.title, Modifier.size(64.dp).clip(RoundedCornerShape(12.dp)), 160) }
                            }, modifier = Modifier.clickable { selected = album })
                    }
                }
                songs.isEmpty() -> item { Text("No available tracks in the first 50 entries.") }
                else -> {
                    item {
                        Text("Showing available songs from the first 50 entries", style = MaterialTheme.typography.bodySmall)
                        TextButton(enabled = !busy, onClick = {
                            selected?.let { vm.saveAlbum(it, songs) }
                            dismiss()
                        }) { Text("Save as playlist") }
                        Row {
                            Button(onClick = { vm.play(songs, stopAtEnd = true); dismiss() }) { Text("Play in order") }
                            TextButton(onClick = { vm.music.enqueueAll(songs); dismiss() }) { Text("Add to queue") }
                        }
                    }
                    itemsIndexed(songs, key = { _, track -> track.id }) { index, track ->
                        TrackRow(track, { vm.play(songs, index, stopAtEnd = true); dismiss() },
                            onLike = { vm.like(track) }, liked = track.id in liked)
                    }
                }
            }
        }
    }
}
