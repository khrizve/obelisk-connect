package com.sorcerer.obelisk.net

import android.util.Log
import okhttp3.*
import okio.ByteString.Companion.toByteString
import java.util.concurrent.TimeUnit

/**
 * Process-wide WebSocket client. The phone is always the WS *client*;
 * the PC app is the WS *server*. Kept as a singleton so the foreground
 * service, the notification listener, and the call receiver can all
 * push messages without binding to each other.
 */
object ObeliskSocket {

    private const val TAG = "ObeliskSocket"

    interface Listener {
        fun onAuthOk(pairKey: String?, hostName: String?)
        fun onAuthFail(reason: String?)
        fun onCommand(type: String, json: org.json.JSONObject)
        fun onFailure(reason: String)
        fun onClosed()
    }

    private var client: OkHttpClient? = null
    private var webSocket: WebSocket? = null
    private var listener: Listener? = null
    private var pendingToken: String? = null
    private var pendingPairKey: String? = null
    private var pendingDevice: String? = null
    private val preAuthQueue = mutableListOf<String>()

    @Volatile var isConnected: Boolean = false
        private set

    fun setListener(l: Listener?) {
        listener = l
    }

    fun connect(url: String, token: String?, pairKey: String?, deviceName: String) {
        disconnect()
        pendingToken = token
        pendingPairKey = pairKey
        pendingDevice = deviceName

        val httpClient = OkHttpClient.Builder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            // Large file transfers can legitimately take a while to flush
            // over a real (possibly congested) LAN. OkHttp's default 10s
            // write timeout was killing the connection mid-transfer purely
            // because the send queue hadn't drained yet, not because
            // anything was actually broken.
            .writeTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .build()
        client = httpClient

        val request = Request.Builder().url(url).build()
        webSocket = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (webSocket !== this@ObeliskSocket.webSocket) return
                Log.i(TAG, "Socket opened, sending auth")
                webSocket.send(Protocol.auth(pendingToken, pendingPairKey, pendingDevice ?: "unknown"))
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (webSocket !== this@ObeliskSocket.webSocket) return
                handleIncoming(text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== this@ObeliskSocket.webSocket) return
                this@ObeliskSocket.webSocket = null
                isConnected = false
                webSocket.close(1000, null)
                listener?.onClosed()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== this@ObeliskSocket.webSocket) return
                this@ObeliskSocket.webSocket = null
                isConnected = false
                listener?.onClosed()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket !== this@ObeliskSocket.webSocket) return
                Log.e(TAG, "Socket failure: ${t.message}")
                this@ObeliskSocket.webSocket = null
                isConnected = false
                listener?.onFailure(t.message ?: "Connection failed")
            }
        })
    }

    private fun handleIncoming(text: String) {
        val json = runCatching { org.json.JSONObject(text) }.getOrNull() ?: return
        when (val type = json.optString("type")) {
            Protocol.AUTH_OK -> {
                isConnected = true
                flushPreAuthQueue()
                val pairKey = json.optString("pairKey").ifBlank { null }
                val hostName = json.optString("hostName").ifBlank { null }
                listener?.onAuthOk(pairKey, hostName)
            }
            Protocol.AUTH_FAIL -> {
                isConnected = false
                listener?.onAuthFail(json.optString("reason"))
            }
            Protocol.PING -> send(Protocol.pong())
            else -> listener?.onCommand(type, json)
        }
    }

    /**
     * Anything sent before auth completes (e.g. an error from screen-capture
     * setup, which can happen milliseconds after connect() is called but
     * before the handshake finishes) used to be silently dropped since
     * webSocket.send() before auth would go nowhere useful. Queue it and
     * deliver it as soon as the PC confirms auth instead.
     */
    fun send(text: String): Boolean {
        if (!isConnected) {
            Log.w(TAG, "send() before auth complete, queueing: $text")
            preAuthQueue.add(text)
            return false
        }
        return webSocket?.send(text) ?: false
    }

    fun sendBinary(bytes: ByteArray): Boolean {
        if (!isConnected) return false
        return webSocket?.send(bytes.toByteString()) ?: false
    }

    private fun flushPreAuthQueue() {
        if (preAuthQueue.isEmpty()) return
        val toSend = preAuthQueue.toList()
        preAuthQueue.clear()
        toSend.forEach { webSocket?.send(it) }
    }

    /**
     * Bytes queued to be written but not yet flushed to the socket. A fast
     * producer (like a file-chunk reader) should watch this and pause
     * rather than piling up an unbounded backlog in memory — that backlog
     * is exactly what was causing OOM crashes on large transfers.
     */
    fun pendingBytes(): Long = webSocket?.queueSize() ?: 0L

    fun disconnect() {
        val ws = webSocket
        webSocket = null
        ws?.close(1000, "bye")
        client?.dispatcher?.executorService?.shutdown()
        client = null
        isConnected = false
        preAuthQueue.clear()
    }
}