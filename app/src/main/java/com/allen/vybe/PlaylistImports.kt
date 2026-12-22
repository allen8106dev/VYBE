package com.allen.vybe

import android.content.Context
import com.allen.vybe.domain.Source
import com.allen.vybe.domain.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

// Only the position and MediaStore ID of device files are local. YouTube owns the playlist.
internal data class ImportSlot(val position: Int, val id: String)

internal fun List<Track>.importSlots() = mapIndexedNotNull { index, track ->
    if (track.source == Source.DEVICE) ImportSlot(index, track.id) else null
}

internal fun mergeImports(cloud: List<Track>, slots: List<ImportSlot>, files: Map<String, Track>): List<Track> {
    val result = cloud.toMutableList()
    var missing = 0
    for (slot in slots) {
        val track = files[slot.id]
        if (track == null) missing++
        else result.add((slot.position - missing).coerceIn(0, result.size), track)
    }
    return result
}

internal class PlaylistImports(private val context: Context) {
    private val prefs = context.getSharedPreferences("playlist_imports", Context.MODE_PRIVATE)
    private val data = MutableStateFlow(prefs.all.mapValues { (_, value) ->
        (value as? String).orEmpty().split(',').mapNotNull { entry ->
            val position = entry.substringBefore('=').toIntOrNull() ?: return@mapNotNull null
            ImportSlot(position, entry.substringAfter('='))
        }
    })
    val entries = data.asStateFlow()

    suspend fun merge(id: String, cloud: List<Track>): List<Track> {
        val slots = data.value[id].orEmpty()
        if (slots.isEmpty()) return cloud
        val files = context.downloads().filter { it.video == null }.associate { "offline:${it.row}" to it.track() }
        return mergeImports(cloud, slots, files)
    }

    fun save(id: String, slots: List<ImportSlot>) {
        if (slots.isEmpty()) {
            prefs.edit().remove(id).apply()
            data.value = data.value - id
        } else {
            prefs.edit().putString(id, slots.joinToString(",") { "${it.position}=${it.id}" }).apply()
            data.value = data.value + (id to slots)
        }
    }

    fun add(id: String, track: Track, size: Int) {
        val slots = data.value[id].orEmpty()
        require(slots.none { it.id == track.id }) { "This song is already in the playlist." }
        save(id, slots + ImportSlot(maxOf(size, (slots.lastOrNull()?.position ?: -1) + 1), track.id))
    }

    fun forget(trackId: String) {
        for ((id, slots) in data.value) {
            val removed = slots.find { it.id == trackId } ?: continue
            save(id, slots.filterNot { it == removed }.map {
                if (it.position > removed.position) it.copy(position = it.position - 1) else it
            })
        }
    }
}
