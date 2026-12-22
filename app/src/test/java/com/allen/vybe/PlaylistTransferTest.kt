package com.allen.vybe

import com.allen.vybe.library.transferEntries
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PlaylistTransferTest {
    @Test fun resumesWithoutDuplicatesAfterInterruptedWrite() = runBlocking {
        val expected = listOf("a", "b", "c")
        val remote = mutableListOf<String>()
        assertTrue(runCatching {
            transferEntries(expected, { remote.toList() }) { remote += it; error("lost response") }
        }.isFailure)
        transferEntries(expected, { remote.toList() }) { remote += it }
        transferEntries(expected, { remote.toList() }) { fail("repeated write") }
        assertEquals(expected, remote)
    }

    @Test fun rejectsConflictsOrMissingConfirmation() = runBlocking {
        val wanted = listOf("a", "b")
        for (actual in listOf(listOf("b"), wanted + "extra", emptyList())) {
            assertTrue(runCatching { transferEntries(wanted, { actual }) {} }.isFailure)
        }
        transferEntries(emptyList(), { emptyList() }) { fail("unexpected insert") }
    }
}
