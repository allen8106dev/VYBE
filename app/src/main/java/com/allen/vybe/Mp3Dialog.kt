package com.allen.vybe

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.allen.vybe.domain.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.net.URI

private val creatorAudioExtensions = setOf("mp3", "m4a", "wav", "ogg", "flac", "aac", "mp4", "webm")

private fun creatorMediaUrl(value: String): URI? = runCatching { mediaLink(value) }.getOrNull()

private fun creatorMediaCanBeSaved(value: String): Boolean = creatorMediaUrl(value)?.path
    ?.substringAfterLast('.')?.lowercase()?.let { it in creatorAudioExtensions } == true

@Composable
fun Mp3Dialog(vm: MuseViewModel, track: Track?, importOnly: Boolean = false, dismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf(track?.title.orEmpty()) }
    var status by remember { mutableStateOf("") }
    var links by remember { mutableStateOf(emptyList<String>()) }
    var loadingLinks by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }

    fun saveAudio(local: Uri?, remote: URI?) {
        if (busy) return
        busy = true
        job = scope.launch {
            try {
                status = if (importOnly) "Saving audio to this device…" else "Saving the creator’s audio…"
                val destination = context.exportMp3(title, local, remote) { amount ->
                    status = if (amount < 0) "Downloading…" else if (amount == 100) "Finishing…" else "Saving audio…"
                }
                val row = android.content.ContentUris.parseId(destination)
                context.getSharedPreferences("download_metadata", 0).edit()
                    .putString("video$row", track?.id)
                    .putString("artist$row", track?.artist)
                    .apply()
                vm.notify(if (importOnly) "Audio imported for offline playback" else "Creator audio saved for offline playback")
                dismiss()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                status = error.message?.takeIf { it.isNotBlank() } ?: "Could not save this audio. Choose another file or check available storage."
            } catch (_: UnsatisfiedLinkError) {
                status = "Audio encoding is unavailable on this device."
            } finally {
                busy = false
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            if (importOnly || title.isBlank()) {
                val displayName = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else "" }.orEmpty()
                title = displayName.substringBeforeLast('.', missingDelimiterValue = displayName)
            }
            saveAudio(uri, null)
        } else if (importOnly) dismiss()
    }

    LaunchedEffect(track?.id, importOnly) {
        if (importOnly) picker.launch(arrayOf("audio/*"))
        else if (track != null) {
            loadingLinks = true
            try { links = vm.creatorDownloads(track.id) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { status = error.message ?: "Could not check the creator’s description." }
            finally { loadingLinks = false }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text(if (importOnly) "Import audio" else "Creator downloads") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (importOnly) {
                    Text(status.ifBlank { "Choose an audio file from your device." })
                    if (!busy && status.isNotBlank()) TextButton(onClick = { picker.launch(arrayOf("audio/*")) }) { Text("Choose another file") }
                } else if (loadingLinks) {
                    Text("Checking links shared by the creator…")
                } else {
                    Text(status.ifBlank { "VYBE checks the links in this video’s description. It can save direct audio files or open the creator’s download page." })
                    links.forEach { link ->
                        val uri = creatorMediaUrl(link)
                        val host = uri?.host.orEmpty()
                        TextButton(enabled = !busy, onClick = {
                            if (creatorMediaCanBeSaved(link)) saveAudio(null, uri)
                            else runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) }
                                .onFailure { status = "No app could open the creator’s download page." }
                        }) {
                            Text(if (creatorMediaCanBeSaved(link)) "Save creator audio" else "Open creator download · $host")
                        }
                    }
                    if (links.isEmpty()) Text("No creator download link was found. You can import an audio file you already have.")
                    if (!busy) OutlinedButton(onClick = { picker.launch(arrayOf("audio/*")) }) { Text("Import audio from this device") }
                }
            }
        },
        confirmButton = {},
        dismissButton = { if (!busy) TextButton(onClick = { job?.cancel(); dismiss() }) { Text("Close") } }
    )
}
