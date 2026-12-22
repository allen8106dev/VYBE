package com.allen.vybe

import com.allen.vybe.browser.MusicQueue
import com.allen.vybe.data.SongEntity
import com.allen.vybe.domain.QueueManager
import com.allen.vybe.domain.Source
import com.allen.vybe.domain.Track
import org.junit.Assert.*
import org.junit.Test

class ImportedSongsTest {
    private val video = Track("abcdefghijk", "Video", "Artist")
    private val file = DownloadedSong(42, "My recording", "Device", null, 100).track()

    @Test fun likesKeepIdentityAcrossStorageAndOfflinePlayback() {
        assertEquals(Source.DEVICE, SongEntity.from(file).track().source)
        assertTrue(QueueManager.libraryPlayable(file))
        assertFalse(QueueManager.libraryPlayable(file.copy(id = "offline:-1")))
        assertEquals(listOf(video), QueueManager.playable(listOf(video, file)))
        val download = DownloadedSong(12, video.title, video.artist, video.id, 100)
        assertEquals(video.id, download.track().id)
        assertEquals("offline:12", video.queueSong(mapOf(video.id to download)).id)
    }

    @Test fun mixedPlaylistPreservesLocalOrderAndSkipsMissingFiles() {
        val other = file.copy(id = "offline:43")
        val mixed = listOf(file, video, other)
        val files = listOf(file, other).associateBy { it.id }
        assertEquals(mixed, mergeImports(listOf(video), mixed.importSlots(), files))
        assertEquals(listOf(video, other), mergeImports(listOf(video), mixed.importSlots(), files - file.id))
        assertEquals(listOf(other, file), mergeImports(emptyList(), listOf(other, file).importSlots(), files))
    }

    @Test fun queueAcceptsBothImportedAndDownloadedSongs() {
        val queue = MusicQueue()
        queue.add(video.queueSong(emptyMap()))
        queue.add(file.queueSong(emptyMap()))
        queue.add(file.copy(id = "offline:43").queueSong(emptyMap()), next = true)
        assertEquals(listOf(video.id, "offline:43", file.id), queue.ids)
        assertTrue(queue.next())
        assertEquals("offline:43", queue.current?.id)
    }
}
