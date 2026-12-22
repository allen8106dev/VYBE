package com.allen.vybe.library

import androidx.room.withTransaction
import com.allen.vybe.MuseApplication
import com.allen.vybe.catalog.YouTubeException
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A partial upload can only be extended when every existing entry matches in order. */
suspend fun transferEntries(
    expected: List<String>,
    read: suspend () -> List<String>,
    append: suspend (String) -> Unit
) {
    val existing = read()
    check(existing == expected.take(existing.size)) { "YouTube playlist changed. Local copy retained." }
    expected.drop(existing.size).forEach { append(it) }
    check(read() == expected) { "Waiting for YouTube to confirm all songs. Retry sync." }
}

// YouTube may briefly return a 404 or stale metadata after a successful write.
// Only poll reads. Never retry an insert on a timer.
private suspend fun <T> confirmed(ready: (T) -> Boolean, read: suspend () -> T): T {
    for (wait in listOf(0L, 1000L, 2000L, 4000L, 8000L)) {
        delay(wait)
        try {
            val result = read()
            if (ready(result)) return result
        } catch (e: YouTubeException) {
            if (e.reason != "playlistNotFound") throw e
        }
    }
    error("YouTube verification pending. Local copy retained. Retry sync.")
}

private val migrationLock = Mutex()

suspend fun MuseApplication.migratePlaylists(progress: (String) -> Unit) = migrationLock.withLock {
    val dao = database.library()
    val pending = dao.playlists()
    if (pending.isEmpty()) return@withLock
    val checkpoints = getSharedPreferences("playlist_transfers", 0)
    for ((index, source) in pending.withIndex()) {
        val entries = dao.entries(source.id)
        val expected = entries.map { it.trackId }
        progress("Moving playlist ${index + 1} of ${pending.size} to YouTube")
        val marker = "RiffPlum transfer ${source.id}"
        val markers = setOf(marker, "VYBE transfer ${source.id}")
        val saved = checkpoints.getString(source.id, null)
        val owned = confirmed<List<com.allen.vybe.domain.MusicPlaylist>>({ lists ->
            saved == null || lists.any { it.id == saved }
        }) { youtube.playlists() }
        // Recover a successful create even if its HTTP response was lost.
        val candidate = if (saved == null) owned.singleOrNull { it.description in markers }
            else checkNotNull(owned.find { it.id == saved }) { "Reconnect the original YouTube account to resume." }
        val id = if (candidate == null) {
            check(owned.none { it.description in markers }) { "Multiple migration targets found. Local copy retained." }
            youtube.createPrivate(source.title, marker)
        } else {
            check(candidate.isPrivate && candidate.title == source.title &&
                candidate.description in (markers + source.description)) { "YouTube playlist changed. Local copy retained." }
            candidate.id
        }
        withContext(Dispatchers.IO) { check(checkpoints.edit().putString(source.id, id).commit()) }
        var position = 0
        var initial = true
        transferEntries(expected, {
            confirmed<List<String>>({ ids -> initial || ids == expected }) { youtube.videoIds(id) }
                .also { position = it.size; initial = false }
        }) { video ->
            progress("Playlist ${index + 1}/${pending.size} - Song ${++position}/${expected.size}")
            youtube.appendVideo(id, video)
        }
        if (candidate?.description != source.description) youtube.rename(id, source.title, source.description)
        confirmed<Boolean>({ it }) {
            val verified = youtube.playlists().find { it.id == id }
            verified != null && verified.isPrivate && verified.title == source.title &&
                verified.description == source.description && youtube.videoIds(id) == expected
        }
        database.withTransaction {
            check(dao.playlists().contains(source) && dao.entries(source.id) == entries)
            dao.delete(source.id)
        }
        checkpoints.edit().remove(source.id).apply()
    }
}
