package com.allen.vybe

import org.junit.Assert.*
import org.junit.Test

class DownloadLinkTest {
    @Test fun acceptsOnlySecureDirectMediaLinks() {
        assertEquals("music.example", mediaLink("https://music.example/song.mp3").host)
        assertTrue(runCatching { mediaLink("https://youtube.com.example/watch?v=video000001") }.isSuccess)
        assertTrue(runCatching { mediaLink("file:///music/example") }.isFailure)
        assertTrue(runCatching { mediaLink("http://music.example/song") }.isFailure)
        assertTrue(runCatching { mediaLink("https://user:pass@music.example/song.mp3") }.isFailure)
    }
}
