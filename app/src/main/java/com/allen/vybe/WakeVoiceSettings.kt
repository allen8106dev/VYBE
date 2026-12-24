package com.allen.vybe

import kotlinx.coroutines.launch
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.allen.vybe.designsystem.Muted

@Composable
fun WakeVoiceSettings(notify: (String)->Unit) {
    val context=LocalContext.current
    val state by WakeVoiceService.state.collectAsStateWithLifecycle()
    fun start() {
        runCatching {ContextCompat.startForegroundService(context,Intent(context,WakeVoiceService::class.java))}
            .onFailure {notify("Could not start listening. Keep RiffPlum open and try again.")}
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){result ->
        if(result[Manifest.permission.RECORD_AUDIO]==true||ContextCompat.checkSelfPermission(context,Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)start()
        else notify("Microphone permission is needed for Hey Music. You can still use the Search microphone.")
    }
    SettingsGroup {Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Icon(Icons.Rounded.Mic,null,tint=MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f).padding(horizontal=12.dp)){Text("Hey Music",fontWeight=FontWeight.Bold);Text(state.status,style=MaterialTheme.typography.bodySmall,color=Muted)}
            Switch(state.enabled,onCheckedChange={enabled ->
                if(!enabled)context.stopService(Intent(context,WakeVoiceService::class.java))
                else permission.launch(if(Build.VERSION.SDK_INT>=33)arrayOf(Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS)else arrayOf(Manifest.permission.RECORD_AUDIO))
            })
        }
        val prefs = remember(context) { context.getSharedPreferences("voice", 0) }
        var feedback by remember { mutableStateOf(prefs.getBoolean("feedback", true)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Hands-free feedback", fontWeight = FontWeight.SemiBold)
                Text("Listening tone and spoken replies with an installed offline English voice.",
                    style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            Switch(feedback, { feedback = it; prefs.edit().putBoolean("feedback", it).apply() })
        }
        fun enabled(name: String, fallback: Boolean) = prefs.getBoolean(name, fallback)
        @Composable fun toggle(label: String, key: String, default: Boolean = true) {
            var on by remember(key) { mutableStateOf(enabled(key, default)) }
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f))
                Switch(on, {
                    on = it
                    prefs.edit().putBoolean(key, it).apply()
                    if (key == "diagnostics") AssistantSession.configure(context)
                })
            }
        }
        @Composable fun amount(label: String, key: String, default: Float) {
            var value by remember { mutableFloatStateOf(prefs.getFloat(key, default)) }
            Text(label + "  " + (value * 100).toInt() + "%")
            Slider(value, { value = it }, onValueChangeFinished = { prefs.edit().putFloat(key, value).apply() },
                valueRange=.05f..1f)
        }
        var advanced by rememberSaveable { mutableStateOf(false) }
        TextButton(onClick={advanced = !advanced}) { Text(if (advanced) "Hide listening options" else "Listening and feedback") }
        if (advanced) {
            var sensitivity by remember { mutableIntStateOf(prefs.getInt("sensitivity", 1)) }
            Text("Wake sensitivity   " + listOf("Conservative", "Balanced", "Sensitive")[sensitivity])
            Slider(sensitivity.toFloat(), { sensitivity = it.toInt(); prefs.edit().putInt("sensitivity", sensitivity).apply() },
                valueRange=0f..2f, steps=1)
            var seconds by remember { mutableIntStateOf(prefs.getInt("clarifySeconds", 10)) }
            Text("Time to answer   $seconds seconds")
            Slider(seconds.toFloat(), { seconds = it.toInt(); prefs.edit().putInt("clarifySeconds", seconds).apply() }, valueRange=4f..15f, steps=10)
            val styles = listOf("Full", "Brief", "Essential", "Tones only")
            var style by remember { mutableIntStateOf(prefs.getInt("style", 1)) }
            TextButton(onClick={style = (style + 1) % styles.size; prefs.edit().putInt("style", style).apply()}) {
                Text("Replies   " + styles[style])
            }
            toggle("Activation tone","chime")
            toggle("Vibration","haptic")
            toggle("Listen only with earphones","headsetOnly",false)
            toggle("Prefer phone microphone","deviceMic",false)
            toggle("Learn from repeated corrections","learn")
            amount("Spoken reply volume","responseVolume",.75f)
            amount("Music level while listening","duck",.10f)
            Text(if (ContextCompat.checkSelfPermission(context,Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)
                "Microphone access granted" else "Microphone access required",style=MaterialTheme.typography.bodySmall)
            if (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                toggle("Debug trace in memory","diagnostics",false)
                val report by AssistantSession.diagnostics.collectAsStateWithLifecycle()
                if (report.isNotBlank()) Text(report, style=MaterialTheme.typography.bodySmall)
            }
        }
        val scope = rememberCoroutineScope()
        var multilingual by remember { mutableStateOf(prefs.getBoolean("whisper", true)) }
        var small by remember { mutableStateOf(prefs.getBoolean("whisperSmall", false)) }
        var progress by remember { mutableStateOf<Int?>(null) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Multilingual titles", fontWeight = FontWeight.SemiBold)
                Text("Whisper listens for titles on this phone. Say Play and a title, or say Play a song and give just the title after the tone. Keep commands in English.",
                    style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            Switch(multilingual, { multilingual = it; prefs.edit().putBoolean("whisper", it).apply() })
        }
        if (multilingual) {
            Text(if (small) "Whisper Small uses more memory and may respond more slowly." else
                "Whisper Base is included. Try Small for difficult titles. Keep this screen open during download.",
                style = MaterialTheme.typography.bodySmall, color = Muted)
            TextButton(enabled = progress == null, onClick = {
                if (small) {
                    small = false
                    prefs.edit().putBoolean("whisperSmall", false).apply()
                } else {
                    progress = 0
                    scope.launch {
                        try {
                            WhisperSize.SMALL.install(context) { progress = it }
                            small = true
                            prefs.edit().putBoolean("whisperSmall", true).apply()
                        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (_: Exception) { notify("Could not install Small. Base is still available.") }
                        finally { progress = null }
                    }
                }
            }) { Text(when {
                progress != null -> "Downloading Small $progress%"
                small -> "Switch to Base"
                WhisperSize.SMALL.file(context).length() == WhisperSize.SMALL.bytes -> "Use Small"
                else -> "Download Small (190 MB)"
            }) }
        }
        Text("To fix the last title, say Hey Music, I meant followed by the correct title. Successful corrections are saved on this phone.", style = MaterialTheme.typography.bodySmall, color = Muted)
        TextButton(onClick = {
            context.getSharedPreferences("spoken_song_corrections", 0).edit().clear().apply()
            notify("Saved title corrections cleared")
        }) { Text("Clear saved corrections") }
        Text("Optional language packs", fontWeight = FontWeight.SemiBold)
        Text("Say Hey Music, play a Hindi song or play a Spanish song. After the tone, say just the title in that language. Commands stay in English.",
            style = MaterialTheme.typography.bodySmall, color = Muted)
        TitleLanguage.entries.forEach { language ->
            var installed by remember { mutableStateOf(language.ready(context)) }
            var busy by remember { mutableStateOf(false) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(language.label, Modifier.weight(1f))
                if (installed) Text("Installed", color = Muted)
                else TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        try {
                            language.download(context)
                            installed = true
                        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (_: Exception) { notify("Download failed. Check your connection and free space.") }
                        finally { busy = false }
                    }
                }) { Text(if (busy) "Downloading..." else if (language == TitleLanguage.HINDI) "Download 42 MB" else "Download 39 MB") }
            }
        }
        Text("Say Hey Music, then speak after the tone or vibration. You can also say it all in one breath. If you hear a question, wait for the tone and answer without repeating Hey Music.",
            style = MaterialTheme.typography.bodySmall)
        Text("Shuffle my liked songs\nPlay my Road Trip playlist\nPlay the album Abbey Road by The Beatles\nPlay Believer from my Road Trip playlist\nPlay track three from my downloads\nSkip thirty seconds\nGo back two songs\nJump to one minute and ten seconds\nWhat song is playing?\nHow much time is left?\nPlay more like this\nPause the music\nSlightly lower the volume\nTurn it up two steps\nSet volume to forty percent\nTurn off autoplay\nStop in twenty minutes\nStop listening",
            style = MaterialTheme.typography.bodyMedium)
        Text("Listens on this phone, including while locked. Hey Music audio stays in memory on this phone. Online searches send text to YouTube. When Hey Music is off, the search microphone uses your phone speech provider, which may process audio online. Continuous listening uses extra battery. Stop here or from the microphone notification. Enable again after restarting the app or phone.",style=MaterialTheme.typography.bodySmall,color=Muted)
        if(state.heard.isNotBlank())Text("Last command: ${state.heard}",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.primary)
    }}
}
