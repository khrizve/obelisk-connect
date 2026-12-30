package com.sorcerer.obelisk

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class LinkStatus { DISCONNECTED, CONNECTING, CONNECTED }

data class TransferEvent(
    val id: Long,
    val message: String,
    val isOutgoing: Boolean
)

data class TransferProgress(
    val fileName: String,
    val isOutgoing: Boolean,
    val bytesDone: Long,
    val totalBytes: Long,
    val currentIndex: Int,
    val totalFiles: Int,
    val speedBytesPerSec: Long = 0L
)

data class TransferRecord(
    val id: Long,
    val label: String,
    val detail: String,
    val isOutgoing: Boolean,
    val timestampMs: Long
)

/**
 * Global, process-wide state so MainActivity, fragments, the foreground
 * service, the notification listener, and the call receiver can all report
 * status without a database. Kept intentionally simple.
 */
object ObeliskState {
    private val _status = MutableStateFlow(LinkStatus.DISCONNECTED)
    val status: StateFlow<LinkStatus> = _status

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError

    private val _connectedHost = MutableStateFlow<String?>(null)
    val connectedHost: StateFlow<String?> = _connectedHost

    private val _connectedIp = MutableStateFlow<String?>(null)
    val connectedIp: StateFlow<String?> = _connectedIp

    private val _connectedSinceMs = MutableStateFlow<Long?>(null)
    val connectedSinceMs: StateFlow<Long?> = _connectedSinceMs

    private val _transferEvent = MutableStateFlow<TransferEvent?>(null)
    val transferEvent: StateFlow<TransferEvent?> = _transferEvent
    private var nextEventId: Long = 1L

    private val _transferProgress = MutableStateFlow<TransferProgress?>(null)
    val transferProgress: StateFlow<TransferProgress?> = _transferProgress

    private val _transferHistory = MutableStateFlow<List<TransferRecord>>(emptyList())
    val transferHistory: StateFlow<List<TransferRecord>> = _transferHistory
    private var nextRecordId: Long = 1L

    private val _lastClipboardFromPc = MutableStateFlow<String?>(null)
    val lastClipboardFromPc: StateFlow<String?> = _lastClipboardFromPc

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

    fun setIp(ip: String?) {
        _connectedIp.value = ip
    }

    fun setConnectedSince(epochMs: Long?) {
        _connectedSinceMs.value = epochMs
    }

    fun emitTransferEvent(message: String, isOutgoing: Boolean) {
        val id = synchronized(this) { nextEventId++ }
        _transferEvent.value = TransferEvent(id = id, message = message, isOutgoing = isOutgoing)
    }

    fun setTransferProgress(progress: TransferProgress?) {
        _transferProgress.value = progress
    }

    fun recordTransfer(label: String, detail: String, isOutgoing: Boolean) {
        synchronized(this) {
            val record = TransferRecord(
                id = nextRecordId++,
                label = label,
                detail = detail,
                isOutgoing = isOutgoing,
                timestampMs = System.currentTimeMillis()
            )
            _transferHistory.value = (listOf(record) + _transferHistory.value).take(25)
        }
    }

    fun clearTransferHistory() {
        synchronized(this) {
            _transferHistory.value = emptyList()
        }
    }

    fun setLastClipboardFromPc(text: String?) {
        _lastClipboardFromPc.value = text
    }
}

class ObeliskApp : Application() {

    companion object {
        const val CHANNEL_ID = "obelisk_service"
        const val SCREEN_PROMPT_CHANNEL_ID = "obelisk_screen_prompt"
        const val TRANSFER_CHANNEL_ID = "obelisk_transfers"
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
            val transferChannel = NotificationChannel(
                TRANSFER_CHANNEL_ID,
                "File Transfers",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Notifies when files finish sending or receiving."
            }
            manager.createNotificationChannel(serviceChannel)
            manager.createNotificationChannel(promptChannel)
            manager.createNotificationChannel(transferChannel)
        }
    }
}
