package com.allen.vybe

import android.app.Application
import com.google.android.gms.auth.api.identity.*
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.tasks.await
import androidx.room.Room
import com.allen.vybe.data.MuseDatabase
import com.allen.vybe.library.LocalPlaylistRepository
import com.allen.vybe.settings.MusePreferences
import com.allen.vybe.catalog.YouTubeRepository

class MuseApplication : Application() {
    override fun onCreate() { super.onCreate(); music }
    val database by lazy { Room.databaseBuilder(this, MuseDatabase::class.java, "muse.db").addMigrations(MuseDatabase.MIGRATION_1_2).build() }
    val localPlaylists by lazy { LocalPlaylistRepository(database) }
    val preferences by lazy { MusePreferences(this) }
    private val accountPrefs by lazy { getSharedPreferences("youtube_connection", MODE_PRIVATE) }
    var restoreAccount: Boolean
        get() = accountPrefs.getBoolean("restore", true)
        set(value) { accountPrefs.edit().putBoolean("restore", value).apply() }

    suspend fun googleGrant() = Identity.getAuthorizationClient(this).authorize(
        AuthorizationRequest.builder().setRequestedScopes(
            listOf(Scope("https://www.googleapis.com/auth/youtube.force-ssl"))
        ).build()
    ).await()

    val youtube by lazy {
        YouTubeRepository { rejected ->
            try {
                Identity.getAuthorizationClient(this).clearToken(
                    ClearTokenRequest.builder().setToken(rejected).build()
                ).await()
                googleGrant().takeUnless { it.hasResolution() }?.accessToken
            } catch (e: com.google.android.gms.common.api.ApiException) {
                if (e.statusCode == 4) null else throw java.io.IOException("Google unavailable", e)
            }
        }
    }
    val music by lazy { MusicController(this) }
}
