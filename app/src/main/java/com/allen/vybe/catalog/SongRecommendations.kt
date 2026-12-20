package com.allen.vybe.catalog

import com.allen.vybe.domain.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.delay

/** Shared by Home and autoplay. No timers, account prompts, or unbounded fetches. */
class SongRecommendations(
    private val load: suspend (Track?)->List<Track>,
    private val clock: ()->Long = { android.os.SystemClock.elapsedRealtime() },
    private val pause: suspend (Long)->Unit = { delay(it) }
) {
    constructor(youtube: YouTubeRepository):this(youtube::recommendations)
    private val lock=Mutex()
    private val cache=linkedMapOf<String,Pair<Long,List<Track>>>()
    private var lastRequest=0L
    private var generation=0L

    suspend fun songs(seed: Track?,excluded: List<Track>,refresh: Boolean=false,priority: Boolean=false): List<Track> {
        val key = seed?.let(RecommendationPolicy::query).orEmpty()
        val stamp = generation
        while (true) {
            // Wait outside the mutex so a background refresh cannot stall a new queue.
            val wait = lock.withLock {
                if (stamp != generation) return emptyList()
                val now = clock()
                val cached = cache[key]?.takeIf { !refresh && now - it.first < 30*60*1000L }
                if (cached != null) {
                    val found = RecommendationPolicy.select(cached.second, excluded)
                    if (found.isNotEmpty() || seed == null) return found
                }
                val remaining = 30000 - (now - lastRequest)
                if (!priority && lastRequest != 0L && remaining > 0) return@withLock remaining
                lastRequest = now
                var tracks = cached?.second ?: load(seed)
                if (stamp != generation) return emptyList()
                if (seed != null && RecommendationPolicy.select(tracks, excluded).isEmpty()) {
                    tracks = tracks + load(null)
                    if (stamp != generation) return emptyList()
                }
                cache[key] = clock() to tracks
                while (cache.size > 12) cache.remove(cache.keys.first())
                return RecommendationPolicy.select(tracks, excluded)
            }
            pause(wait)
        }
    }

    fun cachedFor(seeds: List<Track>): List<Track> = seeds.flatMap { seed ->
        cache[RecommendationPolicy.query(seed)]?.takeIf { clock() - it.first < 30*60*1000L }
            ?.second?.take(4).orEmpty()
    }

    fun clear() { generation++;cache.clear() }
}
