package com.allen.vybe

import android.content.Context
import android.content.ContentUris
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import com.allen.vybe.domain.Track
import com.allen.vybe.browser.QueueSong
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.allen.vybe.designsystem.ActionIcon
import com.allen.vybe.designsystem.EmptyState
import com.allen.vybe.designsystem.Muted
import com.allen.vybe.designsystem.PageTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class DownloadedSong(
    val row: Long,
    val title: String,
    val artist: String,
    val video: String?,
    val size: Long,
    val relativePath: String = "Music/RiffPlum/"
)

internal fun DownloadedSong.track() = Track(video ?: "offline:$row", title, artist)

internal fun Context.libraryId(id: String): String {
    if (!id.startsWith("offline:")) return id
    val row = id.substringAfter(':')
    return getSharedPreferences("download_metadata", 0).getString("video$row", null) ?: id
}

internal fun Context.libraryTrack(song: QueueSong) = song.copy(id = libraryId(song.id)).track()

internal fun com.allen.vybe.domain.Track.queueSong(downloads: Map<String, DownloadedSong>) =
    downloads[id]?.let { saved ->
        com.allen.vybe.browser.QueueSong("offline:${saved.row}", title, artist, artistArtworkUri.orEmpty())
    } ?: com.allen.vybe.browser.QueueSong(id, title, artist, artistArtworkUri.orEmpty())

private val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI

internal suspend fun Context.downloads(): List<DownloadedSong> = withContext(Dispatchers.IO) {
    val metadata = getSharedPreferences("download_metadata", 0)
    contentResolver.query(collection, arrayOf("_id", "_display_name", "_size", "relative_path"),
        "relative_path IN (?, ?) AND mime_type=? AND is_pending=0",
        arrayOf("Music/RiffPlum/", "Music/VYBE/", "audio/mpeg"),
        "date_added DESC, _id DESC")?.use { rows ->
        buildList {
            while (rows.moveToNext()) {
                val row = rows.getLong(0)
                add(DownloadedSong(row, rows.getString(1).removeSuffix(".mp3"),
                    metadata.getString("artist$row", null) ?: "On this device",
                    metadata.getString("video$row", null), rows.getLong(2), rows.getString(3)))
            }
        }
    }.orEmpty()
}

@Composable
internal fun rememberDownloads(): List<DownloadedSong> {
    val context = LocalContext.current
    var serial by remember { mutableIntStateOf(0) }
    DisposableEffect(context) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { serial++ }
        }
        context.contentResolver.registerContentObserver(collection, true, observer)
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    val songs by produceState(emptyList<DownloadedSong>(), serial) {
        value = try { context.downloads() } catch (_: SecurityException) { emptyList() }
    }
    return songs
}

@Composable
fun DownloadsScreen(
    vm: MuseViewModel,
    back: () -> Unit,
    more: (Track) -> Unit,
    importAudioRequested: Boolean = false,
    onImportHandled: () -> Unit = {}
) {
    val songs = rememberDownloads()
    var importing by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("download_order", 0) }
    var order by remember { mutableStateOf(prefs.getString("rows", "").orEmpty().split(',').mapNotNull { it.toLongOrNull() }) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var sort by rememberSaveable { mutableStateOf(prefs.getString("sort", null) ?: "Recently added") }
    fun chooseSort(label: String) {
        sort = label
        prefs.edit().putString("sort", label).apply()
    }
    var sortMenu by remember { mutableStateOf(false) }
    val visible = remember(songs, query, sort, order) {
        songs.filter { it.title.contains(query, true) || it.artist.contains(query, true) }.let { found ->
            when (sort) {
                "Custom order" -> {
                    val positions = order.withIndex().associate { it.value to it.index }
                    found.sortedBy { positions[it.row] ?: Int.MAX_VALUE }
                }
                "Title" -> found.sortedBy { it.title.lowercase() }
                "Artist" -> found.sortedBy { it.artist.lowercase() }
                else -> found
            }
        }
    }
    fun move(from: Int, to: Int) {
        if (from !in visible.indices || to !in visible.indices) return
        order = visible.map { it.row }.toMutableList().apply { add(to, removeAt(from)) }
        prefs.edit().putString("rows", order.joinToString(",")).apply()
    }
    LaunchedEffect(importAudioRequested) {
        if (importAudioRequested) {
            importing = true
            onImportHandled()
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            PageTitle("Downloads", "${songs.size} tracks · ${songs.sumOf { it.size } / 1048576} MB on this device", back,
                action = { ActionIcon(Icons.Rounded.Add, "Import audio") { importing = true } })
        }
        item {
            Card(shape = RoundedCornerShape(28.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Rounded.DownloadDone, null, Modifier.size(46.dp), tint = MaterialTheme.colorScheme.primary)
                    Text("On this device", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                    Text("${songs.size} saved ${if (songs.size == 1) "track" else "tracks"} · on this device", color = Muted)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = { vm.music.playDownloads(visible, 0) }, enabled = visible.isNotEmpty()) {
                            Icon(Icons.Rounded.PlayArrow, null); Text("Play all")
                        }
                        FilledTonalButton(onClick = { vm.music.playDownloads(visible, 0, shuffle = true) }, enabled = visible.isNotEmpty()) {
                            Icon(Icons.Rounded.Shuffle, null); Text("Shuffle")
                        }
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { importing = true }) { Icon(Icons.Rounded.Add, null); Text("Import audio") }
                TextButton(onClick = {
                    editing = !editing
                    query = ""
                    chooseSort("Custom order")
                }, enabled = editing || songs.isNotEmpty()) {
                    Icon(if (editing) Icons.Rounded.Check else Icons.Rounded.Edit, null)
                    Text(if (editing) "Done editing" else "Edit songs")
                }
            }
            if (!editing) OutlinedTextField(query, { query = it.take(150) }, Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp), placeholder = { Text("Find a download") },
                leadingIcon = { Icon(Icons.Rounded.Search, null) }, singleLine = true,
                trailingIcon = { if (query.isNotBlank()) ActionIcon(Icons.Rounded.Close, "Clear search") { query = "" } })
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box {
                    TextButton(onClick = { sortMenu = true }, enabled = !editing) { Icon(Icons.AutoMirrored.Rounded.Sort, null); Text(sort) }
                    DropdownMenu(sortMenu, { sortMenu = false }) {
                        listOf("Recently added", "Custom order", "Title", "Artist").forEach { label ->
                            DropdownMenuItem(text = { Text(label) }, onClick = { chooseSort(label); sortMenu = false })
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                ActionIcon(Icons.AutoMirrored.Rounded.QueueMusic, "Add downloads to queue", enabled = visible.isNotEmpty()) {
                    vm.music.enqueueAll(visible.map { it.track() })
                }
            }
        }
        if (songs.isEmpty()) item {
            EmptyState("Your offline library starts here", "Choose Download MP3 from a song menu or import an audio file.", Icons.Rounded.LibraryMusic)
        } else if (visible.isEmpty()) item { EmptyState("No matching downloads", "Try another title or artist.", Icons.Rounded.Search) }
        itemsIndexed(visible, key = { _, song -> song.row }, contentType = { _, _ -> "download" }) { index, song ->
            val track = song.track()
            Column {
                SavedTrackRow(vm, track, { vm.music.playDownloads(visible, index) }, { more(track) })
                if (editing) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    ActionIcon(Icons.Rounded.KeyboardArrowUp, "Move ${song.title} up", enabled = index > 0) { move(index, index - 1) }
                    ActionIcon(Icons.Rounded.KeyboardArrowDown, "Move ${song.title} down", enabled = index < visible.lastIndex) { move(index, index + 1) }
                }
            }
        }
    }
    if (importing) ImportAudioDialog(vm) { importing = false }
}

internal suspend fun Context.deleteDownload(song: DownloadedSong) = withContext(Dispatchers.IO) {
    val uri = ContentUris.withAppendedId(collection, song.row)
    check(contentResolver.delete(uri, "relative_path=?", arrayOf(song.relativePath)) == 1)
    getSharedPreferences("download_metadata", 0).edit().remove("artist${song.row}").remove("video${song.row}").apply()
}
