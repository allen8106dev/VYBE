package com.allen.vybe

import androidx.test.platform.app.InstrumentationRegistry
import com.allen.vybe.library.migratePlaylists
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Explicit device migration only. Never run cloud writes in the normal test suite. */
class PlaylistMigrationDeviceTest {
    @Test fun migrateAndVerifyPrivateCopies() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("migrate") == "yes")
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as MuseApplication
        check(app.restoreAccount) { "Connect YouTube in Settings first." }
        val grant = app.googleGrant()
        check(!grant.hasResolution()) { "Google needs interactive consent in Settings." }
        app.youtube.connect(checkNotNull(grant.accessToken))
        val dao = app.database.library()
        val originals = dao.playlists().associateWith { p -> dao.entries(p.id).map { it.trackId } }
        app.migratePlaylists { }
        check(dao.playlists().isEmpty())
        val copies = app.youtube.playlists().filter { it.isPrivate }.toMutableList()
        originals.forEach { (source, ids) ->
            val match = copies.firstOrNull { p ->
                p.title == source.title && p.description == source.description && app.youtube.videoIds(p.id) == ids
            }
            check(match != null) { "Could not verify private copy." }
            copies.remove(match)
        }
        val report = android.os.Bundle()
        report.putString("stream", "Verified ${originals.size} private playlists and ${originals.values.sumOf { it.size }} entries.")
        InstrumentationRegistry.getInstrumentation().sendStatus(0, report)
    }
}
