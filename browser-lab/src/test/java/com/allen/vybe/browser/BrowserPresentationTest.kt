package com.allen.vybe.browser

import org.junit.Assert.*
import org.junit.Test

class BrowserPresentationTest {
    @Test fun clockAndDiagnosticsDoNotInvalidateTrackPresentation() {
        val state = BrowserPlayerState(videoId = "7wtfhZwyrcc", title = "Song", position = 1000, status = "Playing", playing = true,
            songs = listOf(QueueSong("7wtfhZwyrcc", "Song")), duration = 90000)
        assertEquals(state.presentation(), state.copy(position = 2000, status = "New diagnostics").presentation())
        assertNotEquals(state.presentation(), state.copy(playing = false).presentation())
        assertNotEquals(state.presentation(), state.copy(duration = 95000).presentation())
        assertNotEquals(state.presentation(), state.copy(artistImage = "updated-image").presentation())
        assertNotEquals(state.presentation(), state.copy(error = "Playback interrupted").presentation())
        assertNotEquals(state.presentation(), state.copy(songs = state.songs + QueueSong("aqz-KE-bpKQ", "Next")).presentation())
    }

    @Test fun displayedProgressStopsAtDurationAndAfterMissingObservations() {
        val playing = BrowserProgress("7wtfhZwyrcc", 1000, 10000, true)
        assertEquals(1500L, playing.estimatedPosition(500))
        assertEquals(3000L, playing.estimatedPosition(20000))
        assertEquals(1000L, playing.copy(playing = false).estimatedPosition(500))
        assertEquals(10000L, playing.copy(position = 9900).estimatedPosition(500))
        assertEquals(1000L, playing.estimatedPosition(-1))
        assertEquals(1500L, playing.copy(duration = 0).estimatedPosition(500))
    }
}
