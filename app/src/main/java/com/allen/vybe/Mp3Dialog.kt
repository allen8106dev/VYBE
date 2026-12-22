package com.allen.vybe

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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
fun ImportAudioDialog(vm: MuseViewModel, dismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }

    fun saveAudio(local: Uri, title: String) {
        if (busy) return
        busy = true
        job = scope.launch {
            try {
                status = "Saving audio to this device..."
                context.exportMp3(title, local, null)
                vm.notify("Audio imported for offline playback")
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
            val displayName = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else "" }.orEmpty()
            saveAudio(uri, displayName.substringBeforeLast('.'))
        } else dismiss()
    }

    LaunchedEffect(Unit) { picker.launch(arrayOf("audio/*")) }
    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text("Import audio") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(status.ifBlank { "Choose an audio file from your device." })
                if (!busy && status.isNotBlank()) TextButton(onClick = { picker.launch(arrayOf("audio/*")) }) { Text("Choose another file") }
            }
        },
        confirmButton = {},
        dismissButton = { if (!busy) TextButton(onClick = { job?.cancel(); dismiss() }) { Text("Close") } }
    )
}
