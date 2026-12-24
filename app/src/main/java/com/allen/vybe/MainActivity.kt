package com.allen.vybe

import android.accounts.Account
import android.accounts.AccountManager
import com.google.android.gms.common.AccountPicker
import android.os.Bundle
import android.content.*
import android.os.IBinder
import androidx.compose.runtime.*
import com.allen.vybe.browser.BrowserPlaybackService
import com.allen.vybe.domain.Track
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import com.allen.vybe.ui.theme.RiffPlumTheme
import com.google.android.gms.auth.api.identity.*
import com.google.android.gms.common.api.Scope

class MainActivity : ComponentActivity() {
    private var incomingSearch by mutableStateOf(0)
    private var incomingVoice by mutableStateOf(0)
    private fun playBrowser(tracks: List<Track>, index: Int) {
        model.play(tracks,index)
    }
    private val model by lazy { ViewModelProvider(this)[MuseViewModel::class.java] }
    private val accountPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val name = result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
        if (name.isNullOrBlank()) model.notify("Google could not identify that account. Please try again.")
        else model.authorize(name)
    }
    private val authorization = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode != RESULT_OK || result.data == null) model.authCancelled()
        else runCatching { Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(result.data) }
            .onSuccess { model.completeAuthorization(it.accessToken) }.onFailure { model.authFailed(it) }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        incomingSearch=savedInstanceState?.getInt("incomingSearch")?:0
        incomingVoice=savedInstanceState?.getInt("incomingVoice")?:0
        if(savedInstanceState==null)handleIntent(intent)
        setContent { RiffPlumTheme { MuseApp(model, onConnect = ::chooseAccount, onDisconnect = ::disconnect, onSwitchAccount = ::chooseAccount, incomingSearch = incomingSearch, incomingVoice = incomingVoice) } }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                model.restoreOnStart()
                model.authorization.collect { pending ->
                    if (pending != null) {
                        model.authorizationLaunched()
                        runCatching { authorization.launch(IntentSenderRequest.Builder(pending.intentSender).build()) }.onFailure { model.authFailed(it) }
                    }
                }
            }
        }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent);setIntent(intent);handleIntent(intent) }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("incomingSearch",incomingSearch);outState.putInt("incomingVoice",incomingVoice)
        super.onSaveInstanceState(outState)
    }
    private fun handleIntent(intent: Intent) {
        when (intent.action) {
            "com.allen.vybe.action.OPEN_FEATURE" -> {
                val command = when (intent.getStringExtra("feature")) {
                    "downloads" -> "open downloads"
                    "liked" -> "open liked songs"
                    "library" -> "open library"
                    "queue" -> "open queue"
                    "player" -> "open player"
                    "settings" -> "open settings"
                    else -> "go home"
                }
                model.music.handleVoice(command)
                return
            }
            "com.allen.vybe.action.MUSIC_COMMAND" -> {
                val command = intent.getStringExtra("command")?.trim()?.take(200).orEmpty()
                if (command.isNotEmpty()) model.music.handleVoice(command)
                return
            }
        }
        if(intent.action==ACTION_VOICE_SEARCH){incomingSearch++;incomingVoice++;return}
        if(intent.action==android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH||intent.action==Intent.ACTION_SEARCH){
            val query=intent.getStringExtra(android.app.SearchManager.QUERY)?.trim()?.take(200).orEmpty().ifBlank {
                val title = intent.getStringExtra(android.provider.MediaStore.EXTRA_MEDIA_TITLE).orEmpty()
                val artist = intent.getStringExtra(android.provider.MediaStore.EXTRA_MEDIA_ARTIST).orEmpty()
                val term = listOf(title, artist).filter(String::isNotBlank).joinToString(" by ").take(200)
                if (term.isNotEmpty() && intent.action == android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
                    "play the song called $term" else term
            }
            if(query.isNotBlank()){
                incomingSearch++
                if(intent.action==android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)model.music.playSearch(query) else model.search(query)
            } else if(intent.action==android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)model.music.command("play") else incomingSearch++
        }
    }
    companion object {const val ACTION_VOICE_SEARCH="com.allen.vybe.action.VOICE_SEARCH"}
    private fun disconnect() {
        val account = model.account.value.name
        val token = model.disconnect()
        val client = Identity.getAuthorizationClient(this)
        val request = RevokeAccessRequest.builder().apply {
            if (account != null) setAccount(Account(account, "com.google"))
        }.setScopes(listOf(Scope("https://www.googleapis.com/auth/youtube.force-ssl"))).build()
        client.revokeAccess(request).addOnFailureListener(this) {
            if (token != null) client.clearToken(ClearTokenRequest.builder().setToken(token).build())
            model.notify("Disconnected in RiffPlum. Manage Google access in Settings if you also want to revoke the grant.")
        }
    }
    private fun chooseAccount() {
        if (!model.canChooseAccount()) return
        val options = AccountPicker.AccountChooserOptions.Builder()
            .setAllowableAccountsTypes(listOf("com.google"))
            .setAlwaysShowAccountPicker(true)
            .apply { model.account.value.name?.let { setSelectedAccount(Account(it, "com.google")) } }
            .build()
        try {
            accountPicker.launch(AccountPicker.newChooseAccountIntent(options))
        } catch (_: ActivityNotFoundException) {
            model.notify("Google account picker unavailable. Check Google Play services.")
        }
    }
}
