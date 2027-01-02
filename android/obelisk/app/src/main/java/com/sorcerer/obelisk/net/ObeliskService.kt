package com.sorcerer.obelisk.net

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.sorcerer.obelisk.LinkStatus
import com.sorcerer.obelisk.ObeliskApp
import com.sorcerer.obelisk.ObeliskState
import com.sorcerer.obelisk.R
import com.sorcerer.obelisk.capture.ScreenCaptureManager
import com.sorcerer.obelisk.capture.ScreenConsentActivity
import com.sorcerer.obelisk.files.FileManagerHandler
import com.sorcerer.obelisk.input.ObeliskInputService
import com.sorcerer.obelisk.ui.MainActivity
import org.json.JSONObject
import java.util.concurrent.Executors

class ObeliskService : Service(), ObeliskSocket.Listener {

    companion object {
        const val EXTRA_IP = "ip"
        const val EXTRA_PORT = "port"
        const val EXTRA_TOKEN = "token"
        const val EXTRA_PAIR_KEY = "pair_key"
        const val EXTRA_DEVICE = "device"
        const val EXTRA_PROJECTION_RESULT_CODE = "proj_result"
        const val EXTRA_PROJECTION_DATA = "proj_data"
        const val NOTIF_ID = 42
        const val NOTIF_SCREEN_PROMPT_ID = 43

        const val ACTION_STOP = "com.sorcerer.obelisk.action.STOP"
        const val ACTION_GRANT_PROJECTION = "com.sorcerer.obelisk.action.GRANT_PROJECTION"
        const val ACTION_DENY_PROJECTION = "com.sorcerer.obelisk.action.DENY_PROJECTION"
    }

    private lateinit var screenCapture: ScreenCaptureManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val discoveryExecutor = Executors.newSingleThreadExecutor()
    private var stopped = false
    private var currentIp: String? = null
    private var currentPort: Int = 53211
    private var usedPairKey: Boolean = false
    private var pendingScreenCodec: String? = null
    private var pendingScreenTransferId: String? = null
    private var pendingScreenTcpPort: Int = 0

    override fun onCreate() {
        super.onCreate()
        screenCapture = ScreenCaptureManager(this).apply {
            onProjectionStopped = {
                mainHandler.post {
                    if (!stopped) {
                        runCatching {
                            startForegroundTyped(
                                buildNotification("Bound to the Obelisk"),
                                withMediaProjection = false
                            )
                        }
                    }
                }
            }
        }
        ObeliskSocket.setListener(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopEverything()
                return START_NOT_STICKY
            }
            ACTION_GRANT_PROJECTION -> {
                cancelScreenPrompt()
                if (stopped) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                val resultCode = intent.getIntExtra(EXTRA_PROJECTION_RESULT_CODE, Int.MIN_VALUE)
                val projData: Intent? = intent.getParcelableExtra(EXTRA_PROJECTION_DATA)
                if (resultCode != Int.MIN_VALUE && projData != null) {
                    // Android 14+ requires starting/promoting the foreground service with
                    // FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION BEFORE calling getMediaProjection().
                    startForegroundTyped(
                        buildNotification("Bound to the Obelisk"),
                        withMediaProjection = true
                    )
                    try {
                        screenCapture.initProjection(resultCode, projData)
                        val codec = pendingScreenCodec
                        val transferId = pendingScreenTransferId
                        val tcpPort = pendingScreenTcpPort
                        pendingScreenCodec = null
                        pendingScreenTransferId = null
                        pendingScreenTcpPort = 0
                        screenCapture.start(currentIp, codec, transferId, tcpPort)
                    } catch (e: Exception) {
                        android.util.Log.e("ObeliskService", "initProjection crashed: ${e.message}")
                        ObeliskSocket.send(Protocol.error("Screen capture setup failed: ${e.message}"))
                    }
                }
                return START_NOT_STICKY
            }
            ACTION_DENY_PROJECTION -> {
                cancelScreenPrompt()
                if (!screenCapture.hasProjection() && !stopped) {
                    runCatching {
                        startForegroundTyped(
                            buildNotification("Bound to the Obelisk"),
                            withMediaProjection = false
                        )
                    }
                }
                ObeliskSocket.send(Protocol.error("Screen sharing was declined on the phone."))
                return START_NOT_STICKY
            }
        }

        stopped = false
        ObeliskSocket.setListener(this)

        // Start as dataSync only — no status-bar cast icon until mirroring is requested.
        startForegroundTyped(buildNotification("Weaving the link…"), withMediaProjection = false)

        val ip = intent?.getStringExtra(EXTRA_IP)
        val port = intent?.getIntExtra(EXTRA_PORT, 53211) ?: 53211
        val token = intent?.getStringExtra(EXTRA_TOKEN)
        val pairKey = intent?.getStringExtra(EXTRA_PAIR_KEY)
        val device = intent?.getStringExtra(EXTRA_DEVICE) ?: Build.MODEL

        if (!ip.isNullOrBlank() && (!token.isNullOrBlank() || !pairKey.isNullOrBlank())) {
            currentIp = ip
            currentPort = port
            usedPairKey = !pairKey.isNullOrBlank()
            ObeliskState.setStatus(LinkStatus.CONNECTING)

            if (usedPairKey && !pairKey.isNullOrBlank()) {
                ObeliskState.setHost("Searching local network…")
                discoveryExecutor.execute {
                    val discovered = LanDiscovery.discover(pairKey, timeoutMs = 900)
                    mainHandler.post {
                        if (stopped) return@post
                        val targetIp = discovered?.ip ?: ip
                        val targetPort = discovered?.port ?: port
                        currentIp = targetIp
                        currentPort = targetPort
                        val wsUrl = "ws://$targetIp:$targetPort/ws"
                        ObeliskState.setIp(targetIp)
                        ObeliskState.setHost("$targetIp:$targetPort")
                        ObeliskSocket.connect(wsUrl, token, pairKey, device)
                    }
                }
            } else {
                val wsUrl = "ws://$ip:$port/ws"
                ObeliskState.setIp(ip)
                ObeliskState.setHost("$ip:$port")
                ObeliskSocket.connect(wsUrl, token, pairKey, device)
            }
        }

        return START_NOT_STICKY
    }

    private fun startForegroundTyped(notification: Notification, withMediaProjection: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val type = if (withMediaProjection) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            }
            ServiceCompat.startForeground(this, NOTIF_ID, notification, type)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopEverything()
        super.onDestroy()
    }

    private fun stopEverything() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { stopEverything() }
            return
        }
        if (stopped) return
        stopped = true

        cancelScreenPrompt()
        pendingScreenCodec = null
        pendingScreenTransferId = null
        pendingScreenTcpPort = 0
        FileManagerHandler.cancelAllUploads(this)
        ObeliskSocket.setListener(null)
        screenCapture.release()
        ObeliskSocket.disconnect()
        ObeliskState.setConnectedSince(null)
        ObeliskState.setHost(null)
        ObeliskState.setIp(null)
        ObeliskState.setStatus(LinkStatus.DISCONNECTED)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // ---- ObeliskSocket.Listener ----

    override fun onAuthOk(pairKey: String?, hostName: String?) {
        val ip = currentIp
        if (!pairKey.isNullOrBlank() && !ip.isNullOrBlank()) {
            TrustedHostStore.save(
                this,
                TrustedHost(
                    ip = ip,
                    port = currentPort,
                    name = hostName ?: "Obelisk PC",
                    pairKey = pairKey
                )
            )
        }
        ObeliskState.setConnectedSince(System.currentTimeMillis())
        ObeliskState.setStatus(LinkStatus.CONNECTED)
        ObeliskState.setError(null)
        ObeliskSocket.send(Protocol.inputStatus(ObeliskInputService.isRunning()))
        mainHandler.post {
            if (!stopped) {
                updateNotification("Bound to the Obelisk")
            }
        }
    }

    override fun onAuthFail(reason: String?) {
        if (usedPairKey) {
            TrustedHostStore.clear(this)
        }
        ObeliskState.setError(reason ?: "The sigil was rejected by the obelisk.")
        stopEverything()
    }

    override fun onFailure(reason: String) {
        if (ObeliskState.status.value == LinkStatus.CONNECTING) {
            val message = if (usedPairKey) {
                "Could not reach your PC (${currentIp ?: "unknown"}). Open Obelisk on your PC or scan a new sigil."
            } else {
                "Could not connect to the obelisk: $reason"
            }
            ObeliskState.setError(message)
        }
        stopEverything()
    }

    override fun onCommand(type: String, json: JSONObject) {
        when (type) {
            Protocol.START_SCREEN -> {
                val mode = json.optString("mode")
                if (mode.isNotBlank()) screenCapture.setQualityMode(mode)
                val codec = json.optString("codec").ifBlank { null }
                val transferId = json.optString("transferId").ifBlank { null }
                val tcpPort = json.optInt("tcpPort", 0)
                if (screenCapture.hasProjection()) {
                    pendingScreenCodec = null
                    pendingScreenTransferId = null
                    pendingScreenTcpPort = 0
                    screenCapture.start(currentIp, codec, transferId, tcpPort)
                } else {
                    pendingScreenCodec = codec
                    pendingScreenTransferId = transferId
                    pendingScreenTcpPort = tcpPort
                    requestOnDemandScreenConsent()
                }
            }
            Protocol.STOP_SCREEN -> {
                cancelScreenPrompt()
                pendingScreenCodec = null
                pendingScreenTransferId = null
                pendingScreenTcpPort = 0
                screenCapture.stop()
            }
            Protocol.CHANGE_SCREEN -> {
                val mode = json.optString("mode")
                if (mode.isNotBlank()) screenCapture.setQualityMode(mode)
                pendingScreenCodec = json.optString("codec").ifBlank { null }
                pendingScreenTransferId = json.optString("transferId").ifBlank { null }
                pendingScreenTcpPort = json.optInt("tcpPort", 0)
                screenCapture.release()
                requestOnDemandScreenConsent()
            }
            Protocol.SCREEN_QUALITY -> {
                val mode = json.optString("mode")
                if (mode.isNotBlank()) screenCapture.setQualityMode(mode)
            }
            Protocol.INPUT -> {
                if (!ObeliskInputService.dispatch(json)) {
                    ObeliskSocket.send(Protocol.inputStatus(false))
                }
            }
            Protocol.LIST_DIR -> {
                val path = json.optString("path", "").ifBlank { FileManagerHandler.defaultRoot() }
                FileManagerHandler.listDir(path)
            }
            Protocol.GET_FILE -> {
                val path = json.optString("path", "")
                val transferId = json.optString("transferId").ifBlank { null }
                val tcpPort = json.optInt("tcpPort", 0)
                if (path.isNotBlank()) FileManagerHandler.getFile(path, currentIp, transferId, tcpPort)
            }
            Protocol.GET_THUMBNAIL -> {
                val path = json.optString("path", "")
                if (path.isNotBlank()) FileManagerHandler.getThumbnail(path)
            }
            Protocol.CLIPBOARD -> {
                val text = json.optString("text", "")
                if (text.isNotEmpty()) {
                    mainHandler.post {
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("Obelisk", text))
                        ObeliskState.setLastClipboardFromPc(text)
                        ObeliskState.recordTransfer(
                            label = "Clipboard from PC",
                            detail = text.replace('\n', ' ').take(72),
                            isOutgoing = false
                        )
                        ObeliskState.emitTransferEvent("Clipboard received from PC", isOutgoing = false)
                    }
                }
            }
            Protocol.UPLOAD_META -> FileManagerHandler.handleUploadMeta(this, json)
            Protocol.UPLOAD_CHUNK -> FileManagerHandler.handleUploadChunk(this, json)
            Protocol.UPLOAD_COMPLETE -> FileManagerHandler.handleUploadComplete(this, json)
            Protocol.TCP_UPLOAD_OFFER -> FileManagerHandler.handleTcpUploadOffer(this, currentIp, json)
            Protocol.TCP_PUSH_READY -> FileManagerHandler.onTcpPushReady(json)
            Protocol.TCP_PUSH_ACK -> FileManagerHandler.onTcpPushAck(json)
        }
    }

    override fun onClosed() {
        stopEverything()
    }

    private fun requestOnDemandScreenConsent() {
        ObeliskSocket.send(Protocol.screenPending())
        mainHandler.post {
            if (stopped) return@post
            val consentIntent = Intent(this, ScreenConsentActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (ObeliskState.isAppInForeground) {
                startActivity(consentIntent)
            } else {
                showScreenPromptNotification(consentIntent)
            }
        }
    }

    private fun showScreenPromptNotification(consentIntent: Intent) {
        val pendingIntent = PendingIntent.getActivity(
            this, 1, consentIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif = NotificationCompat.Builder(this, ObeliskApp.SCREEN_PROMPT_CHANNEL_ID)
            .setContentTitle("Allow Screen Mirroring")
            .setContentText("Your PC wants to view your screen. Tap to approve.")
            .setSmallIcon(R.drawable.ic_rune_notif)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIF_SCREEN_PROMPT_ID, notif)
    }

    private fun cancelScreenPrompt() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.cancel(NOTIF_SCREEN_PROMPT_ID)
    }

    // ---- Notification ----

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, ObeliskApp.CHANNEL_ID)
            .setContentTitle("Obelisk")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_rune_notif)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIF_ID, buildNotification(text))
    }
}
