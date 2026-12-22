package com.allen.vybe

import org.junit.Assert.*
import org.junit.Test

class DownloadLinkTest {
    @Test fun buildsRequestsForOnlyOneVideoAndFixedServiceHost() {
        val request = conversionRequest("YYUH0Chiiis")
        assertEquals("app.argonfetch.dev", request.host)
        assertEquals("url=https://www.youtube.com/watch?v=YYUH0Chiiis", request.query)
        assertTrue(runCatching { conversionRequest("bad&url=abc") }.isFailure)
        assertTrue(runCatching { AudioSource("../bad", "audio/mpeg").uri }.isFailure)
        assertEquals("format=mp3", AudioSource("key_1", "audio/mpeg").uri.query)
        assertNull(AudioSource("key_2", "audio/mp4").uri.query)
    }

    @Test fun acceptsOnlySecureDirectMediaLinks() {
        assertEquals("music.example", mediaLink("https://music.example/song.mp3").host)
        assertTrue(runCatching { mediaLink("https://youtube.com.example/watch?v=video000001") }.isSuccess)
        assertTrue(runCatching { mediaLink("file:///music/example") }.isFailure)
        assertTrue(runCatching { mediaLink("http://music.example/song") }.isFailure)
        assertTrue(runCatching { mediaLink("https://user:pass@music.example/song.mp3") }.isFailure)
    }
}
