package com.allen.vybe

import com.allen.vybe.auth.GoogleSession
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class GoogleSessionTest {
    private class Unauthorized : Exception()
    private suspend fun GoogleSession.request() = execute({ it is Unauthorized }) {
        if (it == "old") throw Unauthorized()
        it
    }

    @Test fun concurrentFailuresShareRenewal() = runBlocking {
        var calls = 0
        val session = GoogleSession { calls++; yield(); "fresh" }
        session.connect("old")
        assertEquals(List(10) { "fresh" }, List(10) { async { session.request() } }.awaitAll())
        assertEquals(1, calls)
    }

    @Test fun switchingAccountsRejectsOldResponsesAndRenewals() = runBlocking {
        val renewal = CompletableDeferred<String>()
        val response = CompletableDeferred<String>()
        val session = GoogleSession { renewal.await() }
        session.connect("old")
        val renewing = async { runCatching { session.request() } }
        val reading = async { runCatching { session.execute({ false }) { response.await() } } }
        yield()
        session.connect("new")
        response.complete("old playlists")
        renewal.complete("old renewed")
        assertTrue(renewing.await().isFailure)
        assertTrue(reading.await().isFailure)
        assertEquals("new", session.execute({ false }) { it })
        assertFalse(session.requiresConsent.value)
    }

    @Test fun disconnectDuringRenewalWins() = runBlocking {
        val gate = CompletableDeferred<String>()
        val session = GoogleSession { gate.await() }
        session.connect("old")
        val result = async { runCatching { session.request() } }
        yield()
        session.disconnect()
        gate.complete("fresh")
        assertTrue(result.await().isFailure)
        assertFalse(session.connected)
    }

    @Test fun consentAndSecondRejectionStopRetrying() = runBlocking {
        for (value in listOf(null, "old")) {
            var attempts = 0
            val session = GoogleSession { attempts++; value }
            session.connect("old")
            assertTrue(runCatching { session.request() }.exceptionOrNull() is Unauthorized)
            assertEquals(1, attempts)
            assertTrue(session.requiresConsent.value)
            assertFalse(session.connected)
        }
    }

    @Test fun networkFailurePreservesGrantAndDoesNotReplayWrites() = runBlocking {
        val session = GoogleSession { error("unexpected renewal") }
        session.connect("old")
        var sends = 0
        runCatching { session.execute<Unit>({ it is Unauthorized }) { sends++; throw java.io.IOException() } }
        assertEquals(1, sends)
        assertTrue(session.connected)
    }
}
