package com.allen.vybe

import android.os.SystemClock
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.allen.vybe.browser.*
import com.allen.vybe.designsystem.Muted
import com.allen.vybe.lyrics.LyricLine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull

/** Only visible progress controls run a frame clock. Never advances beyond two missed observations. */
@Composable
internal fun rememberPlaybackPosition(player: BrowserPlayerState, live: Boolean): State<Long> {
    if (!live) return rememberUpdatedState(player.position)
    val owner = LocalLifecycleOwner.current
    val position = remember(player.videoId) {
        mutableLongStateOf(BrowserPlaybackService.latest.takeIf { it.videoId == player.videoId }?.position ?: 0)
    }
    LaunchedEffect(owner, player.videoId) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            BrowserPlaybackService.progress.collectLatest { sample ->
                if (sample.videoId != player.videoId) { position.longValue = 0; return@collectLatest }
                val observed = sample.observedAt.takeIf { it > 0 } ?: SystemClock.elapsedRealtime()
                position.longValue = sample.estimatedPosition(SystemClock.elapsedRealtime() - observed)
                if (sample.playing) {
                    while (isActive) {
                        withInfiniteAnimationFrameNanos { }
                        val elapsed = (SystemClock.elapsedRealtime() - observed).coerceAtLeast(0)
                        position.longValue = sample.estimatedPosition(elapsed)
                        if (elapsed >= 2000) break
                    }
                }
            }
        }
    }
    return position
}

@Composable
internal fun PlayerTimeline(engine: BrowserPlaybackService?, player: BrowserPlayerState, live: Boolean) {
    val position by rememberPlaybackPosition(player, live)
    var drag by remember(player.videoId) { mutableStateOf<Float?>(null) }
    var seeking by remember(player.videoId) { mutableStateOf<Float?>(null) }
    LaunchedEffect(seeking, player.videoId) {
        val target = seeking ?: return@LaunchedEffect
        if(live) withTimeoutOrNull(3000) {
            BrowserPlaybackService.progress.first {
                it.videoId == player.videoId && kotlin.math.abs(it.position - target.toLong()) <= 1500
            }
        }
        seeking = null
    }
    val duration = player.duration.coerceAtLeast(1).toFloat()
    Slider(
        value = (drag ?: seeking ?: position.toFloat()).coerceIn(0f, duration),
        onValueChange = { drag = it },
        onValueChangeFinished = { drag?.let { seeking = it; engine?.seek(it.toLong()) }; drag = null },
        valueRange = 0f..duration, enabled = player.duration > 0
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(timeLabel((drag ?: seeking ?: position.toFloat()).toLong()), color = Muted, style = MaterialTheme.typography.bodySmall)
        Text(timeLabel(player.duration), color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun MiniPlayerProgress(player: BrowserPlayerState, live: Boolean) {
    val position = rememberPlaybackPosition(player, live)
    if (player.duration > 0) LinearProgressIndicator(
        progress = { (position.value.toFloat() / player.duration).coerceIn(0f, 1f) },
        modifier = Modifier.fillMaxWidth().height(2.dp)
    )
}

@Composable
internal fun LyricPreview(lines: List<LyricLine>, player: BrowserPlayerState, live: Boolean) {
    val active = if (live) {
        val updates = remember(lines, player.videoId) {
            BrowserPlaybackService.progress.map { sample ->
                if (sample.videoId == player.videoId) lines.indexOfLast { it.at <= sample.position } else -1
            }.distinctUntilChanged()
        }
        val current = BrowserPlaybackService.latest
        updates.collectAsStateWithLifecycle(initialValue = if(current.videoId == player.videoId) lines.indexOfLast { it.at <= current.position } else -1).value
    } else lines.indexOfLast { it.at <= player.position }
    val first = (active - 1).coerceAtLeast(0)
    for (index in first until minOf(first + 4, lines.size)) {
        Text(lines[index].text, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
            color = if(index == active) Color.White else Color.White.copy(alpha = .4f))
    }
}

@Composable
internal fun LiveFullScreenLyrics(player: BrowserPlayerState, lines: List<LyricLine>, plain: String, source: String, live: Boolean, dismiss: () -> Unit) {
    val progress = if(live) BrowserPlaybackService.progress.collectAsStateWithLifecycle(initialValue = BrowserPlaybackService.latest.progress()).value else player.progress()
    FullScreenLyrics(player.title, player.artist, lines, plain, source, if(progress.videoId == player.videoId) progress.position else 0, dismiss)
}
