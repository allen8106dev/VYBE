package com.allen.vybe

import android.accounts.Account
import android.app.Application
import com.google.android.gms.auth.api.identity.*
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.tasks.await
import androidx.room.Room
import com.allen.vybe.data.MuseDatabase
import com.allen.vybe.settings.MusePreferences
import com.allen.vybe.catalog.YouTubeRepository

class MuseApplication : Application() {
    override fun onCreate() { super.onCreate(); music }
    val database by lazy { Room.databaseBuilder(this, MuseDatabase::class.java, "muse.db").addMigrations(MuseDatabase.MIGRATION_1_2).build() }
    val preferences by lazy { MusePreferences(this) }
    private val accountPrefs by lazy { getSharedPreferences("youtube_connection", MODE_PRIVATE) }
    val restoreAccount: Boolean
        get() = accountPrefs.getBoolean("restore", false) && !selectedAccountName.isNullOrBlank()

    val selectedAccountName: String? get() = accountPrefs.getString("selected", null)

    fun rememberAccount(name: String?) {
        accountPrefs.edit().putString("selected", name).putBoolean("restore", !name.isNullOrBlank()).apply()
    }

    suspend fun googleGrant(name: String? = selectedAccountName) = Identity.getAuthorizationClient(this).authorize(
        AuthorizationRequest.builder().apply {
            if (name != null) setAccount(Account(name, "com.google"))
        }.setRequestedScopes(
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
    internal val imports by lazy { PlaylistImports(this) }
    val music by lazy { MusicController(this) }
}
