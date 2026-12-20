package com.allen.vybe.auth

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A renewed credential belongs to the same connection. Disconnect invalidates in-flight work. */
class GoogleSession(private val renew: suspend (String) -> String?) {
    class Credential(val token: String, val connection: Any = Any())
    @Volatile private var current: Credential? = null
    private val lock = Mutex()
    private val expired = MutableStateFlow(false)
    val requiresConsent = expired.asStateFlow()
    val connected get() = current != null

    @Synchronized fun connect(token: String) {
        require(token.isNotBlank())
        current = Credential(token)
        expired.value = false
    }

    @Synchronized fun disconnect(): String? {
        val previous = current
        current = null
        expired.value = false
        return previous?.token
    }

    private fun active(connection: Any): Credential =
        checkNotNull(current?.takeIf { it.connection === connection }) { "Account changed. Please retry." }

    suspend fun <T> execute(unauthorized: (Exception) -> Boolean, send: suspend (String) -> T): T {
        var credential = checkNotNull(current) { "Connect your YouTube account in Settings first." }
        for (attempt in 0..1) {
            currentCoroutineContext().ensureActive()
            active(credential.connection)
            try {
                val result = send(credential.token)
                active(credential.connection)
                return result
            } catch (failure: Exception) {
                if (!unauthorized(failure)) throw failure
                credential = lock.withLock {
                    val latest = active(credential.connection)
                    if (latest !== credential && attempt == 0) return@withLock latest
                    if (latest !== credential) throw failure
                    val replacement = if (attempt == 0) renew(latest.token) else null
                    currentCoroutineContext().ensureActive()
                    synchronized(this) {
                        active(latest.connection)
                        if (replacement.isNullOrBlank()) {
                            current = null
                            expired.value = true
                            throw failure
                        }
                        Credential(replacement, latest.connection).also { current = it }
                    }
                }
            }
        }
        error("Authorization failed")
    }
}
