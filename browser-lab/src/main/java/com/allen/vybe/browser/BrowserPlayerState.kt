package com.allen.vybe.browser

data class BrowserPlayerState(
    val videoId: String = "", val title: String = "Connecting…", val artist: String = "",
    val playing: Boolean = false, val position: Long = 0, val duration: Long = 0,
    val index: Int = 0, val count: Int = 0, val status: String = "", val queue: List<String> = emptyList(),
    val artistImage: String = "", val songs: List<QueueSong> = emptyList(),
    val shuffle: Boolean = false, val repeat: Int = 0, val canNext: Boolean = false,
    val sleepUntil: Long = 0, val error: String? = null, val observedAt: Long = 0
)

/** Transport and track information, independent of the observation clock and diagnostics. */
fun BrowserPlayerState.presentation() = copy(position = 0, status = "", observedAt = 0)

data class BrowserProgress(val videoId: String, val position: Long, val duration: Long, val playing: Boolean, val observedAt: Long = 0)
fun BrowserPlayerState.progress() = BrowserProgress(videoId, position, duration, playing, observedAt)

/** Display interpolation only; transport and media-session state always use observed positions. */
fun BrowserProgress.estimatedPosition(elapsed: Long): Long {
    val estimate = position.coerceAtLeast(0) + if(playing) elapsed.coerceIn(0, 2000) else 0
    return if(duration > 0) estimate.coerceAtMost(duration) else estimate
}
