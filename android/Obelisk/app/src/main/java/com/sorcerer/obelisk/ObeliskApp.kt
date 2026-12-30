package com.sorcerer.obelisk

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class LinkStatus { DISCONNECTED, CONNECTING, CONNECTED }

/**
 * Global, process-wide state so MainActivity, the foreground service,
 * the notification listener, and the call receiver can all report
 * status without a database. Kept intentionally simple.
 */
object ObeliskState {
    private val _status = MutableStateFlow(LinkStatus.DISCONNECTED)
    val status: StateFlow<LinkStatus> = _status

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError

    private val _connectedHost = MutableStateFlow<String?>(null)
    val connectedHost: StateFlow<String?> = _connectedHost

    private val _connectedSinceMs = MutableStateFlow<Long?>(null)
    val connectedSinceMs: StateFlow<Long?> = _connectedSinceMs

    @Volatile var isAppInForeground: Boolean = false

    fun setStatus(s: LinkStatus) {
        _status.value = s
    }

    fun setError(message: String?) {
        _lastError.value = message
    }

    fun setHost(host: String?) {
        _connectedHost.value = host
    }

    fun setConnectedSince(epochMs: Long?) {
        _connectedSinceMs.value = epochMs
    }
}

class ObeliskApp : Application() {

    companion object {
        const val CHANNEL_ID = "obelisk_service"
        const val SCREEN_PROMPT_CHANNEL_ID = "obelisk_screen_prompt"
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val serviceChannel = NotificationChannel(
                CHANNEL_ID,
                "Obelisk Bridge",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps the link to your PC alive."
            }
            val promptChannel = NotificationChannel(
                SCREEN_PROMPT_CHANNEL_ID,
                "Screen Mirror Requests",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Prompts when your PC requests screen mirroring."
            }
            manager.createNotificationChannel(serviceChannel)
            manager.createNotificationChannel(promptChannel)
        }
    }
}
