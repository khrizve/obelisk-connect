package com.sorcerer.obelisk.files

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import android.util.Base64
import android.util.Log
import androidx.core.app.NotificationCompat
import com.sorcerer.obelisk.ObeliskApp
import com.sorcerer.obelisk.ObeliskState
import com.sorcerer.obelisk.R
import com.sorcerer.obelisk.TransferProgress
import com.sorcerer.obelisk.net.ObeliskSocket
import com.sorcerer.obelisk.net.Protocol
import com.sorcerer.obelisk.ui.MainActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Handles directory listing, thumbnails, PC -> Phone streaming uploads
 * (direct raw TCP with legacy WS fallback), and Phone -> PC multi-file
 * pushes (direct raw TCP) with live speed, progress, and notifications.
 */
object FileManagerHandler {

    private const val CHUNK_SIZE = 512 * 1024
    private const val TCP_CHUNK_SIZE = 1024 * 1024
    private const val TCP_CONNECT_TIMEOUT_MS = 8000
    private const val TCP_READ_TIMEOUT_MS = 15000
    private const val THUMB_TARGET_PX = 160
    private const val MAX_QUEUED_BYTES = 4L * 1024 * 1024
    private const val THROTTLE_POLL_MS = 25L
    private const val PROGRESS_EMIT_INTERVAL_MS = 150L
    private const val NOTIF_EMIT_INTERVAL_MS = 700L
    private const val NOTIF_TRANSFER_ID = 44

    private val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")
    private val pushExecutor = Executors.newSingleThreadExecutor()
    private val receiveExecutor = Executors.newSingleThreadExecutor()
    private val fetchExecutor = Executors.newSingleThreadExecutor()
    private val notifExecutor = Executors.newSingleThreadExecutor()

    private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()

    private class PendingPushReady(
        val latch: CountDownLatch = CountDownLatch(1),
        @Volatile var port: Int = -1
    )

    private class PendingPushAck(
        val latch: CountDownLatch = CountDownLatch(1),
        @Volatile var ok: Boolean = false
    )

    private val pushReadyLatches = ConcurrentHashMap<String, PendingPushReady>()
    private val pushAckLatches = ConcurrentHashMap<String, PendingPushAck>()

    private class IncomingUpload(
        val file: File,
        val dir: String,
        val stream: FileOutputStream,
        val totalSize: Long,
        val batchIndex: Int,
        val batchTotal: Int,
        var receivedBytes: Long = 0L,
        var lastProgressEmitMs: Long = 0L
    )

    private val incomingUploads = ConcurrentHashMap<String, IncomingUpload>()

    fun defaultRoot(): String = Environment.getExternalStorageDirectory().absolutePath

    fun isImage(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in imageExtensions

    fun listDir(path: String) {
        val dir = File(path)
        if (!dir.exists() || !dir.isDirectory) {
            ObeliskSocket.send(Protocol.error("Not a directory: $path"))
            return
        }
        val files = dir.listFiles()
        if (files == null) {
            ObeliskSocket.send(Protocol.error(
                "Cannot read \"$path\" — grant \"All-files access\" on the phone (see the Rites tab) and try again."
            ))
            return
        }
        val entries = JSONArray()
        files.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() })).forEach { f ->
            entries.put(
                JSONObject()
                    .put("name", f.name)
                    .put("isDir", f.isDirectory)
                    .put("size", if (f.isDirectory) 0 else f.length())
                    .put("modified", f.lastModified())
            )
        }
        val response = JSONObject()
            .put("type", Protocol.DIR_LISTING)
            .put("path", dir.absolutePath)
            .put("entries", entries)
        ObeliskSocket.send(response.toString())
    }

    fun getFile(path: String, pcIp: String? = null, transferId: String? = null, tcpPort: Int = 0) {
        val file = File(path)
        if (!file.exists() || !file.isFile) {
            ObeliskSocket.send(Protocol.error("File not found: $path"))
            return
        }

        if (!pcIp.isNullOrBlank() && !transferId.isNullOrBlank() && tcpPort > 0) {
            fetchExecutor.execute {
                val socket = Socket()
                activeSockets.add(socket)
                val startMs = System.currentTimeMillis()
                var sentBytes = 0L
                try {
                    // Leave kernel TCP buffer sizes and Nagle untouched so Android auto-tuning uses 4-8 MB.
                    socket.connect(InetSocketAddress(pcIp, tcpPort), TCP_CONNECT_TIMEOUT_MS)
                    val out = socket.getOutputStream()
                    out.write("$transferId\n".toByteArray(Charsets.UTF_8))
                    out.flush()

                    file.inputStream().use { input ->
                        val buffer = ByteArray(TCP_CHUNK_SIZE)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            out.write(buffer, 0, read)
                            sentBytes += read
                        }
                    }
                    out.flush()
                    runCatching { socket.shutdownOutput() }
                    val sec = ((System.currentTimeMillis() - startMs).coerceAtLeast(1L)) / 1000.0
                    val mb = sentBytes / (1024.0 * 1024.0)
                    Log.i("FileManagerHandler", String.format("TCP getFile finished: %s (%.1f MB in %.2f s, %.1f MB/s)", file.name, mb, sec, mb / sec))
                } catch (e: Exception) {
                    Log.e("FileManagerHandler", "TCP getFile failed for ${file.name}: ${e.message}")
                    if (ObeliskSocket.isConnected) {
                        ObeliskSocket.send(Protocol.error("Transfer failed for ${file.name}: ${e.message}"))
                    }
                } finally {
                    activeSockets.remove(socket)
                    runCatching { socket.close() }
                }
            }
            return
        }

        Thread {
            try {
                val size = file.length()
                val totalChunks = ((size + CHUNK_SIZE - 1) / CHUNK_SIZE).toInt().coerceAtLeast(1)

                ObeliskSocket.send(
                    JSONObject()
                        .put("type", Protocol.FILE_META)
                        .put("path", file.absolutePath)
                        .put("name", file.name)
                        .put("size", size)
                        .put("totalChunks", totalChunks)
                        .toString()
                )

                var aborted = false
                file.inputStream().use { input ->
                    val buffer = ByteArray(CHUNK_SIZE)
                    var index = 0
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break

                        if (!waitForSendCapacity()) {
                            Log.w("FileManagerHandler", "Link dropped mid-transfer for ${file.name} at chunk $index")
                            aborted = true
                            break
                        }

                        val chunkBytes = if (read == buffer.size) buffer else buffer.copyOf(read)
                        val b64 = Base64.encodeToString(chunkBytes, Base64.NO_WRAP)
                        ObeliskSocket.send(
                            JSONObject()
                                .put("type", Protocol.FILE_CHUNK)
                                .put("path", file.absolutePath)
                                .put("index", index)
                                .put("data", b64)
                                .toString()
                        )
                        index++
                    }
                }

                if (!aborted) {
                    ObeliskSocket.send(
                        JSONObject().put("type", Protocol.FILE_COMPLETE).put("path", file.absolutePath).toString()
                    )
                }
            } catch (e: Exception) {
                ObeliskSocket.send(Protocol.error("Transfer failed for ${file.name}: ${e.message}"))
            }
        }.start()
    }

    private fun waitForSendCapacity(): Boolean {
        while (ObeliskSocket.pendingBytes() > MAX_QUEUED_BYTES) {
            if (!ObeliskSocket.isConnected) return false
            Thread.sleep(THROTTLE_POLL_MS)
        }
        return ObeliskSocket.isConnected
    }

    fun getThumbnail(path: String) {
        val file = File(path)
        if (!file.exists() || !file.isFile || !isImage(file.name)) {
            ObeliskSocket.send(Protocol.error("No thumbnail available: $path"))
            return
        }
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= THUMB_TARGET_PX &&
                bounds.outHeight / (sample * 2) >= THUMB_TARGET_PX
            ) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bitmap: Bitmap = BitmapFactory.decodeFile(file.absolutePath, opts) ?: run {
                ObeliskSocket.send(Protocol.error("Could not decode image: ${file.name}"))
                return
            }
            val stream = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 55, stream)
            bitmap.recycle()
            val b64 = Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
            val response = JSONObject()
                .put("type", Protocol.THUMBNAIL_DATA)
                .put("path", file.absolutePath)
                .put("data", b64)
            ObeliskSocket.send(response.toString())
        } catch (e: Exception) {
            ObeliskSocket.send(Protocol.error("Thumbnail failed for ${file.name}: ${e.message}"))
        }
    }

    // ---- PC -> Phone direct raw TCP upload receiver ----

    fun handleTcpUploadOffer(context: Context, pcIp: String?, json: JSONObject) {
        val transferId = json.optString("transferId")
        val port = json.optInt("port", 0)
        val rawName = json.optString("name").ifBlank { "uploaded_file" }
        val safeName = File(rawName).name
        val rawDir = json.optString("dir")
        val totalSize = json.optLong("size", 0L).coerceAtLeast(0L)
        val batchIndex = json.optInt("batchIndex", 1).coerceAtLeast(1)
        val batchTotal = json.optInt("batchTotal", 1).coerceAtLeast(1)
        if (transferId.isBlank() || port <= 0 || pcIp.isNullOrBlank()) {
            ObeliskSocket.send(Protocol.error("Invalid TCP upload offer for \"$safeName\"."))
            return
        }

        val appContext = context.applicationContext
        receiveExecutor.execute {
            var targetDir = if (rawDir.isNotBlank()) File(rawDir) else File(defaultRoot())
            if (!targetDir.exists() || !targetDir.isDirectory || !targetDir.canWrite()) {
                targetDir = File(defaultRoot())
            }
            val destFile = uniqueFileIn(targetDir, safeName)
            val socket = Socket()
            activeSockets.add(socket)
            var receivedBytes = 0L
            var completed = false
            val startMs = System.currentTimeMillis()

            try {
                // Leave kernel TCP buffer sizes and Nagle untouched so Android auto-tuning uses 4-16 MB.
                socket.soTimeout = TCP_READ_TIMEOUT_MS
                socket.connect(InetSocketAddress(pcIp, port), TCP_CONNECT_TIMEOUT_MS)

                val out = socket.getOutputStream()
                out.write("$transferId\n".toByteArray(Charsets.UTF_8))
                out.flush()

                val startProgress = TransferProgress(
                    fileName = destFile.name,
                    isOutgoing = false,
                    bytesDone = 0L,
                    totalBytes = totalSize,
                    currentIndex = batchIndex,
                    totalFiles = batchTotal,
                    speedBytesPerSec = 0L
                )
                ObeliskState.setTransferProgress(startProgress)
                notifyProgressAsync(appContext, startProgress)

                val input = socket.getInputStream()
                val buffer = ByteArray(TCP_CHUNK_SIZE)
                var lastEmitMs = System.currentTimeMillis()
                var lastNotifMs = lastEmitMs
                var lastEmitBytes = 0L
                var smoothedBps = 0L

                BufferedOutputStream(FileOutputStream(destFile), TCP_CHUNK_SIZE).use { fileOut ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        fileOut.write(buffer, 0, read)
                        receivedBytes += read

                        val now = System.currentTimeMillis()
                        val dt = now - lastEmitMs
                        if (dt >= PROGRESS_EMIT_INTERVAL_MS || (totalSize > 0L && receivedBytes >= totalSize)) {
                            if (dt >= 10L) {
                                val instBps = ((receivedBytes - lastEmitBytes) * 1000L) / dt
                                smoothedBps = if (smoothedBps > 0L) {
                                    (smoothedBps * 65L + instBps * 35L) / 100L
                                } else instBps
                                lastEmitMs = now
                                lastEmitBytes = receivedBytes
                            }
                            val p = TransferProgress(
                                fileName = destFile.name,
                                isOutgoing = false,
                                bytesDone = receivedBytes,
                                totalBytes = totalSize,
                                currentIndex = batchIndex,
                                totalFiles = batchTotal,
                                speedBytesPerSec = smoothedBps
                            )
                            ObeliskState.setTransferProgress(p)
                            if (now - lastNotifMs >= NOTIF_EMIT_INTERVAL_MS) {
                                lastNotifMs = now
                                notifyProgressAsync(appContext, p)
                            }
                        }
                    }
                    fileOut.flush()
                }

                if (totalSize <= 0L || receivedBytes >= totalSize) {
                    completed = true
                    val sec = ((System.currentTimeMillis() - startMs).coerceAtLeast(1L)) / 1000.0
                    val mb = receivedBytes / (1024.0 * 1024.0)
                    Log.i("FileManagerHandler", String.format("TCP receive finished: %s (%.1f MB in %.2f s, %.1f MB/s)", destFile.name, mb, sec, mb / sec))
                    MediaScannerConnection.scanFile(
                        appContext,
                        arrayOf(destFile.absolutePath),
                        null,
                        null
                    )
                    ObeliskSocket.send(Protocol.uploadAck(transferId, destFile.name, targetDir.absolutePath))
                    ObeliskState.recordTransfer(
                        label = destFile.name,
                        detail = "Received · ${formatBytes(receivedBytes)}",
                        isOutgoing = false
                    )
                    if (batchIndex >= batchTotal) {
                        ObeliskState.setTransferProgress(null)
                        val summary = if (batchTotal > 1) {
                            "Received $batchTotal files from PC"
                        } else {
                            "Received ${destFile.name}"
                        }
                        notifyCompleteAsync(appContext, "Transfer complete", summary)
                        ObeliskState.emitTransferEvent(summary, isOutgoing = false)
                    }
                } else {
                    throw IllegalStateException("Stream ended early ($receivedBytes / $totalSize bytes)")
                }
            } catch (e: Exception) {
                Log.e("FileManagerHandler", "handleTcpUploadOffer failed: ${e.message}")
                if (!completed) {
                    runCatching { destFile.delete() }
                }
                ObeliskState.setTransferProgress(null)
                cancelTransferNotificationAsync(appContext)
                if (ObeliskSocket.isConnected) {
                    ObeliskSocket.send(Protocol.error("Upload failed for \"${destFile.name}\": ${e.message}"))
                }
            } finally {
                activeSockets.remove(socket)
                runCatching { socket.close() }
            }
        }
    }

    fun onTcpPushReady(json: JSONObject) {
        val transferId = json.optString("transferId")
        val port = json.optInt("port", -1)
        pushReadyLatches[transferId]?.let { pending ->
            pending.port = port
            pending.latch.countDown()
        }
    }

    fun onTcpPushAck(json: JSONObject) {
        val transferId = json.optString("transferId")
        pushAckLatches[transferId]?.let { pending ->
            pending.ok = true
            pending.latch.countDown()
        }
    }

    // ---- PC -> Phone streaming upload receiver (legacy WS fallback) ----

    fun handleUploadMeta(context: Context, json: JSONObject) {
        val transferId = json.optString("transferId")
        val rawName = json.optString("name").ifBlank { "uploaded_file" }
        val safeName = File(rawName).name
        val rawDir = json.optString("dir")
        val totalSize = json.optLong("size", 0L).coerceAtLeast(0L)
        val batchIndex = json.optInt("batchIndex", 1).coerceAtLeast(1)
        val batchTotal = json.optInt("batchTotal", 1).coerceAtLeast(1)
        if (transferId.isBlank()) return

        try {
            var targetDir = if (rawDir.isNotBlank()) File(rawDir) else File(defaultRoot())
            if (!targetDir.exists() || !targetDir.isDirectory || !targetDir.canWrite()) {
                targetDir = File(defaultRoot())
            }
            val destFile = uniqueFileIn(targetDir, safeName)
            val stream = FileOutputStream(destFile)
            val upload = IncomingUpload(
                file = destFile,
                dir = targetDir.absolutePath,
                stream = stream,
                totalSize = totalSize,
                batchIndex = batchIndex,
                batchTotal = batchTotal,
                lastProgressEmitMs = System.currentTimeMillis()
            )
            incomingUploads[transferId] = upload

            val progress = TransferProgress(
                fileName = destFile.name,
                isOutgoing = false,
                bytesDone = 0L,
                totalBytes = totalSize,
                currentIndex = batchIndex,
                totalFiles = batchTotal
            )
            ObeliskState.setTransferProgress(progress)
            notifyProgress(context, progress)
        } catch (e: Exception) {
            Log.e("FileManagerHandler", "handleUploadMeta failed: ${e.message}")
            ObeliskSocket.send(Protocol.error("Cannot save \"$safeName\": ${e.message}"))
        }
    }

    fun handleUploadChunk(context: Context, json: JSONObject) {
        val transferId = json.optString("transferId")
        val upload = incomingUploads[transferId] ?: return
        val b64 = json.optString("data")
        if (b64.isEmpty()) return
        try {
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            val progressToEmit: TransferProgress?
            synchronized(upload) {
                upload.stream.write(bytes)
                upload.receivedBytes += bytes.size
                val now = System.currentTimeMillis()
                if (now - upload.lastProgressEmitMs >= PROGRESS_EMIT_INTERVAL_MS ||
                    (upload.totalSize > 0L && upload.receivedBytes >= upload.totalSize)
                ) {
                    upload.lastProgressEmitMs = now
                    progressToEmit = TransferProgress(
                        fileName = upload.file.name,
                        isOutgoing = false,
                        bytesDone = upload.receivedBytes,
                        totalBytes = upload.totalSize,
                        currentIndex = upload.batchIndex,
                        totalFiles = upload.batchTotal
                    )
                } else {
                    progressToEmit = null
                }
            }
            if (progressToEmit != null) {
                ObeliskState.setTransferProgress(progressToEmit)
                notifyProgress(context, progressToEmit)
            }
        } catch (e: Exception) {
            Log.e("FileManagerHandler", "handleUploadChunk failed: ${e.message}")
            incomingUploads.remove(transferId)
            runCatching { upload.stream.close() }
            runCatching { upload.file.delete() }
            ObeliskState.setTransferProgress(null)
            cancelTransferNotificationAsync(context)
            ObeliskSocket.send(Protocol.error("Upload failed for \"${upload.file.name}\": ${e.message}"))
        }
    }

    fun handleUploadComplete(context: Context, json: JSONObject) {
        val transferId = json.optString("transferId")
        val upload = incomingUploads.remove(transferId) ?: return
        try {
            synchronized(upload) {
                upload.stream.flush()
                upload.stream.close()
            }
            MediaScannerConnection.scanFile(
                context.applicationContext,
                arrayOf(upload.file.absolutePath),
                null,
                null
            )
            ObeliskSocket.send(Protocol.uploadAck(transferId, upload.file.name, upload.dir))
            ObeliskState.recordTransfer(
                label = upload.file.name,
                detail = "Received · ${formatBytes(upload.receivedBytes)}",
                isOutgoing = false
            )

            val batchDone = upload.batchIndex >= upload.batchTotal || incomingUploads.isEmpty()
            if (batchDone) {
                ObeliskState.setTransferProgress(null)
                val summary = if (upload.batchTotal > 1) {
                    "Received ${upload.batchTotal} files from PC"
                } else {
                    "Received ${upload.file.name}"
                }
                notifyCompleteAsync(context, "Transfer complete", summary)
                ObeliskState.emitTransferEvent(summary, isOutgoing = false)
            }
        } catch (e: Exception) {
            Log.e("FileManagerHandler", "handleUploadComplete failed: ${e.message}")
            ObeliskState.setTransferProgress(null)
            cancelTransferNotificationAsync(context)
            ObeliskSocket.send(Protocol.error("Failed to finalize \"${upload.file.name}\": ${e.message}"))
        }
    }

    fun cancelAllUploads(context: Context) {
        val sockets = activeSockets.toList()
        activeSockets.clear()
        sockets.forEach { s -> runCatching { s.close() } }

        val readyPending = pushReadyLatches.values.toList()
        pushReadyLatches.clear()
        readyPending.forEach { it.latch.countDown() }

        val ackPending = pushAckLatches.values.toList()
        pushAckLatches.clear()
        ackPending.forEach { it.latch.countDown() }

        val pending = incomingUploads.values.toList()
        incomingUploads.clear()
        pending.forEach { upload ->
            runCatching { upload.stream.close() }
            runCatching { upload.file.delete() }
        }
        ObeliskState.setTransferProgress(null)
        cancelTransferNotificationAsync(context)
    }

    private fun uniqueFileIn(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var counter = 1
        while (candidate.exists()) {
            candidate = File(dir, "$base ($counter)$ext")
            counter++
        }
        return candidate
    }

    // ---- Phone -> PC serialized multi-file push ----

    fun pushUris(context: Context, uris: List<Uri>) {
        if (uris.isEmpty()) return
        val appContext = context.applicationContext
        val snapshot = uris.toList()
        pushExecutor.execute {
            val totalFiles = snapshot.size
            var sentCount = 0
            var lastName = ""
            var aborted = false

            for ((idx, uri) in snapshot.withIndex()) {
                val batchIndex = idx + 1
                try {
                    val cr = appContext.contentResolver
                    var displayName = "shared_file"
                    var fileSize = 0L
                    cr.query(
                        uri,
                        arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                        null,
                        null,
                        null
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                            if (nameIdx >= 0) {
                                cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { displayName = it }
                            }
                            if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                                fileSize = cursor.getLong(sizeIdx)
                            }
                        }
                    }

                    lastName = displayName
                    val pcIp = ObeliskState.connectedIp.value

                    if (!pcIp.isNullOrBlank()) {
                        val transferId = UUID.randomUUID().toString()
                        val ready = PendingPushReady()
                        val ack = PendingPushAck()
                        pushReadyLatches[transferId] = ready
                        pushAckLatches[transferId] = ack

                        var sentBytes = 0L
                        var fileAborted = false

                        try {
                            ObeliskSocket.send(
                                JSONObject()
                                    .put("type", Protocol.TCP_PUSH_REQUEST)
                                    .put("transferId", transferId)
                                    .put("name", displayName)
                                    .put("size", fileSize)
                                    .put("batchIndex", batchIndex)
                                    .put("batchTotal", totalFiles)
                                    .toString()
                            )

                            val gotReady = ready.latch.await(10L, TimeUnit.SECONDS)
                            pushReadyLatches.remove(transferId)
                            if (!gotReady || ready.port <= 0 || !ObeliskSocket.isConnected) {
                                pushAckLatches.remove(transferId)
                                if (!ObeliskSocket.isConnected) {
                                    aborted = true
                                    break
                                }
                                ObeliskSocket.send(Protocol.error("PC did not open transfer channel for \"$displayName\"."))
                                continue
                            }

                            val inputStream = cr.openInputStream(uri)
                            if (inputStream == null) {
                                pushAckLatches.remove(transferId)
                                ObeliskSocket.send(Protocol.error("Could not read \"$displayName\"."))
                                continue
                            }

                            val s = Socket()
                            activeSockets.add(s)
                            val startMs = System.currentTimeMillis()
                            try {
                                // Leave kernel TCP buffer sizes and Nagle untouched so Android auto-tuning uses 4-8 MB.
                                s.connect(InetSocketAddress(pcIp, ready.port), TCP_CONNECT_TIMEOUT_MS)

                                val out = s.getOutputStream()
                                out.write("$transferId\n".toByteArray(Charsets.UTF_8))
                                out.flush()

                                val startProgress = TransferProgress(
                                    fileName = displayName,
                                    isOutgoing = true,
                                    bytesDone = 0L,
                                    totalBytes = fileSize,
                                    currentIndex = batchIndex,
                                    totalFiles = totalFiles,
                                    speedBytesPerSec = 0L
                                )
                                ObeliskState.setTransferProgress(startProgress)
                                notifyProgressAsync(appContext, startProgress)

                                var lastEmitMs = System.currentTimeMillis()
                                var lastNotifMs = lastEmitMs
                                var lastEmitBytes = 0L
                                var smoothedBps = 0L

                                inputStream.use { input ->
                                    val buffer = ByteArray(TCP_CHUNK_SIZE)
                                    while (true) {
                                        val read = input.read(buffer)
                                        if (read <= 0) break
                                        if (!ObeliskSocket.isConnected) {
                                            fileAborted = true
                                            aborted = true
                                            break
                                        }
                                        out.write(buffer, 0, read)
                                        sentBytes += read

                                        val now = System.currentTimeMillis()
                                        val dt = now - lastEmitMs
                                        if (dt >= PROGRESS_EMIT_INTERVAL_MS || (fileSize > 0L && sentBytes >= fileSize)) {
                                            if (dt >= 10L) {
                                                val instBps = ((sentBytes - lastEmitBytes) * 1000L) / dt
                                                smoothedBps = if (smoothedBps > 0L) {
                                                    (smoothedBps * 65L + instBps * 35L) / 100L
                                                } else instBps
                                                lastEmitMs = now
                                                lastEmitBytes = sentBytes
                                            }
                                            val p = TransferProgress(
                                                fileName = displayName,
                                                isOutgoing = true,
                                                bytesDone = sentBytes,
                                                totalBytes = fileSize,
                                                currentIndex = batchIndex,
                                                totalFiles = totalFiles,
                                                speedBytesPerSec = smoothedBps
                                            )
                                            ObeliskState.setTransferProgress(p)
                                            if (now - lastNotifMs >= NOTIF_EMIT_INTERVAL_MS) {
                                                lastNotifMs = now
                                                notifyProgressAsync(appContext, p)
                                            }
                                        }
                                    }
                                }

                                out.flush()
                                runCatching { s.shutdownOutput() }
                                val sec = ((System.currentTimeMillis() - startMs).coerceAtLeast(1L)) / 1000.0
                                val mb = sentBytes / (1024.0 * 1024.0)
                                Log.i("FileManagerHandler", String.format("TCP push finished: %s (%.1f MB in %.2f s, %.1f MB/s)", displayName, mb, sec, mb / sec))
                            } finally {
                                activeSockets.remove(s)
                                runCatching { s.close() }
                            }

                            if (!fileAborted) {
                                val gotAck = ack.latch.await(15L, TimeUnit.SECONDS)
                                if (gotAck && ack.ok) {
                                    sentCount++
                                    ObeliskState.recordTransfer(
                                        label = displayName,
                                        detail = "Sent · ${formatBytes(sentBytes)}",
                                        isOutgoing = true
                                    )
                                } else if (!ObeliskSocket.isConnected) {
                                    aborted = true
                                    break
                                } else {
                                    ObeliskSocket.send(Protocol.error("PC did not confirm receipt of \"$displayName\"."))
                                }
                            } else {
                                break
                            }
                        } finally {
                            pushReadyLatches.remove(transferId)
                            pushAckLatches.remove(transferId)
                        }
                        continue
                    }

                    val pushPath = "push://${UUID.randomUUID()}/$displayName"
                    val totalChunks = if (fileSize > 0L) {
                        ((fileSize + CHUNK_SIZE - 1) / CHUNK_SIZE).toInt().coerceAtLeast(1)
                    } else 1

                    ObeliskSocket.send(
                        JSONObject()
                            .put("type", Protocol.FILE_META)
                            .put("path", pushPath)
                            .put("name", displayName)
                            .put("size", fileSize)
                            .put("totalChunks", totalChunks)
                            .put("batchIndex", batchIndex)
                            .put("batchTotal", totalFiles)
                            .toString()
                    )

                    val startProgress = TransferProgress(
                        fileName = displayName,
                        isOutgoing = true,
                        bytesDone = 0L,
                        totalBytes = fileSize,
                        currentIndex = batchIndex,
                        totalFiles = totalFiles
                    )
                    ObeliskState.setTransferProgress(startProgress)
                    notifyProgress(appContext, startProgress)

                    var sentBytes = 0L
                    var lastEmit = System.currentTimeMillis()
                    var fileAborted = false

                    val inputStream = cr.openInputStream(uri)
                    if (inputStream == null) {
                        ObeliskSocket.send(Protocol.error("Could not read \"$displayName\"."))
                        continue
                    }

                    inputStream.use { input ->
                        val buffer = ByteArray(CHUNK_SIZE)
                        var chunkIndex = 0
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break

                            if (!waitForSendCapacity()) {
                                fileAborted = true
                                aborted = true
                                break
                            }

                            val chunkBytes = if (read == buffer.size) buffer else buffer.copyOf(read)
                            val b64 = Base64.encodeToString(chunkBytes, Base64.NO_WRAP)
                            ObeliskSocket.send(
                                JSONObject()
                                    .put("type", Protocol.FILE_CHUNK)
                                    .put("path", pushPath)
                                    .put("index", chunkIndex)
                                    .put("data", b64)
                                    .toString()
                            )
                            chunkIndex++
                            sentBytes += read

                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= PROGRESS_EMIT_INTERVAL_MS || (fileSize > 0L && sentBytes >= fileSize)) {
                                lastEmit = now
                                val p = TransferProgress(
                                    fileName = displayName,
                                    isOutgoing = true,
                                    bytesDone = sentBytes,
                                    totalBytes = fileSize,
                                    currentIndex = batchIndex,
                                    totalFiles = totalFiles
                                )
                                ObeliskState.setTransferProgress(p)
                                notifyProgress(appContext, p)
                            }
                        }
                    }

                    if (!fileAborted) {
                        ObeliskSocket.send(
                            JSONObject()
                                .put("type", Protocol.FILE_COMPLETE)
                                .put("path", pushPath)
                                .toString()
                        )
                        sentCount++
                        ObeliskState.recordTransfer(
                            label = displayName,
                            detail = "Sent · ${formatBytes(sentBytes)}",
                            isOutgoing = true
                        )
                    } else {
                        break
                    }
                } catch (e: Exception) {
                    Log.e("FileManagerHandler", "pushUris error: ${e.message}")
                    ObeliskSocket.send(Protocol.error("File push failed: ${e.message}"))
                }
            }

            ObeliskState.setTransferProgress(null)
            if (sentCount > 0 && !aborted) {
                val summary = if (sentCount > 1) {
                    "Sent $sentCount files to PC"
                } else {
                    "Sent $lastName to PC"
                }
                notifyCompleteAsync(appContext, "Transfer complete", summary)
                ObeliskState.emitTransferEvent(summary, isOutgoing = true)
            } else {
                cancelTransferNotificationAsync(appContext)
            }
        }
    }

    // ---- Notifications & formatting ----

    private fun openAppIntent(context: Context): PendingIntent {
        return PendingIntent.getActivity(
            context,
            2,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun notifyProgressAsync(context: Context, p: TransferProgress) {
        val appContext = context.applicationContext
        notifExecutor.execute { notifyProgress(appContext, p) }
    }

    private fun notifyCompleteAsync(context: Context, title: String, body: String) {
        val appContext = context.applicationContext
        notifExecutor.execute { notifyComplete(appContext, title, body) }
    }

    private fun cancelTransferNotificationAsync(context: Context) {
        val appContext = context.applicationContext
        notifExecutor.execute { cancelTransferNotification(appContext) }
    }

    private fun notifyProgress(context: Context, p: TransferProgress) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val verb = if (p.isOutgoing) "Sending" else "Receiving"
        val count = if (p.totalFiles > 1) " (${p.currentIndex}/${p.totalFiles})" else ""
        val max = 100
        val indeterminate = p.totalBytes <= 0L
        val pct = if (indeterminate) 0 else ((p.bytesDone * 100L) / p.totalBytes).toInt().coerceIn(0, 100)

        val speedPrefix = formatSpeed(p.speedBytesPerSec).let { if (it.isNotEmpty()) "$it · " else "" }
        val bodyText = if (indeterminate) {
            "$speedPrefix${formatBytes(p.bytesDone)}"
        } else {
            "$pct% · $speedPrefix${formatBytes(p.bytesDone)} / ${formatBytes(p.totalBytes)}"
        }

        val notif = NotificationCompat.Builder(context, ObeliskApp.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_rune_notif)
            .setContentTitle("$verb$count · ${p.fileName}")
            .setContentText(bodyText)
            .setProgress(max, pct, indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent(context))
            .build()
        manager.notify(NOTIF_TRANSFER_ID, notif)
    }

    private fun notifyComplete(context: Context, title: String, body: String) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val notif = NotificationCompat.Builder(context, ObeliskApp.TRANSFER_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_rune_notif)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setOngoing(false)
            .setContentIntent(openAppIntent(context))
            .build()
        manager.notify(NOTIF_TRANSFER_ID, notif)
    }

    private fun cancelTransferNotification(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        manager.cancel(NOTIF_TRANSFER_ID)
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format("%.2f GB", bytes / gb)
            bytes >= mb -> String.format("%.1f MB", bytes / mb)
            bytes >= kb -> String.format("%.0f KB", bytes / kb)
            else -> "$bytes B"
        }
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec < 1024L) return ""
        val mb = 1024.0 * 1024.0
        return if (bytesPerSec >= 1024L * 1024L) {
            String.format("%.1f MB/s", bytesPerSec / mb)
        } else {
            String.format("%.0f KB/s", bytesPerSec / 1024.0)
        }
    }
}
