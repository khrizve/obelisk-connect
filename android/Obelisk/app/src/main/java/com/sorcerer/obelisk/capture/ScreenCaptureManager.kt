package com.sorcerer.obelisk.capture

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.util.DisplayMetrics
import android.util.Log
import androidx.core.graphics.createBitmap
import com.sorcerer.obelisk.ObeliskState
import com.sorcerer.obelisk.net.Protocol
import com.sorcerer.obelisk.net.ObeliskSocket
import java.io.ByteArrayOutputStream

/**
 * Captures the device screen via MediaProjection and streams it as a
 * sequence of JPEG frames (base64) over the WebSocket. This is a
 * "screenshot stream" rather than an H.264 video feed — simpler, more
 * robust across devices, and plenty smooth at 6-10 fps on a LAN.
 */
class ScreenCaptureManager(private val context: Context) {

    private var mediaProjection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null

    private var displayManager: DisplayManager? = null
    private var displayListener: DisplayManager.DisplayListener? = null

    enum class QualityMode { AUTO, HD, LOW }

    private data class CaptureProfile(
        val longEdge: Int,
        val jpegQuality: Int,
        val minFrameIntervalMs: Long,
        val maxPendingBytes: Long
    )

    companion object {
        private val PROFILE_HD = CaptureProfile(1600, 80, 33L, 120 * 1024L)
        private val PROFILE_MID = CaptureProfile(1152, 65, 50L, 64 * 1024L)
        private val PROFILE_LOW = CaptureProfile(854, 52, 66L, 40 * 1024L)
        private val AUTO_TIERS = arrayOf(PROFILE_HD, PROFILE_MID, PROFILE_LOW)
        private const val TRANSFER_THROTTLE_INTERVAL_MS = 1000L
        private const val TRANSFER_MAX_PENDING_BYTES = 32 * 1024L
        private const val TRANSFER_JPEG_QUALITY = 50
    }

    private var frameWidth = 0
    private var frameHeight = 0
    private var lastSentAt = 0L
    private var paused = true
    private var drainScheduled = false
    private var reusableBitmap: Bitmap? = null
    private val jpegStream = ByteArrayOutputStream(128 * 1024)

    @Volatile private var h264Encoder: H264ScreenEncoder? = null
    private var h264ModeSnapshot: QualityMode? = null

    @Volatile var qualityMode: QualityMode = QualityMode.AUTO
        private set
    @Volatile private var autoTier: Int = 0
    private var backpressureStreak: Int = 0
    private var cleanFrameStreak: Int = 0
    private var lastTierChangeAt: Long = 0L

    var onProjectionStopped: (() -> Unit)? = null

    private data class H264Profile(
        val longEdge: Int,
        val bitrateBps: Int,
        val fps: Int,
        val autoAdapt: Boolean
    )

    private fun h264ProfileFor(mode: QualityMode): H264Profile = when (mode) {
        QualityMode.HD -> H264Profile(1600, 8_000_000, 60, false)
        QualityMode.LOW -> H264Profile(960, 1_800_000, 30, false)
        QualityMode.AUTO -> H264Profile(1600, 6_000_000, 60, true)
    }

    private fun activeProfile(): CaptureProfile = when (qualityMode) {
        QualityMode.HD -> PROFILE_HD
        QualityMode.LOW -> PROFILE_LOW
        QualityMode.AUTO -> AUTO_TIERS[autoTier.coerceIn(0, AUTO_TIERS.lastIndex)]
    }

    fun setQualityMode(mode: String) {
        val nextMode = when (mode.lowercase()) {
            "hd" -> QualityMode.HD
            "low" -> QualityMode.LOW
            else -> QualityMode.AUTO
        }
        val prevMode = qualityMode
        qualityMode = nextMode
        backpressureStreak = 0
        cleanFrameStreak = 0
        lastTierChangeAt = 0L
        if (nextMode == QualityMode.AUTO) {
            autoTier = 0
        }
        Log.i("ScreenCapture", "Quality mode set to $nextMode (tier=$autoTier)")

        val enc = h264Encoder
        if (enc != null) {
            val prevLow = (prevMode == QualityMode.LOW)
            val nextLow = (nextMode == QualityMode.LOW)
            val prof = h264ProfileFor(nextMode)
            if (prevLow != nextLow) {
                handler?.post { resizeCaptureIfNeeded() }
            } else {
                h264ModeSnapshot = nextMode
                enc.updateTargetBitrate(prof.bitrateBps, prof.autoAdapt)
            }
            return
        }
        handler?.post { resizeCaptureIfNeeded() }
    }

    fun hasProjection(): Boolean = mediaProjection != null

    fun initProjection(resultCode: Int, data: Intent) {
        if (mediaProjection != null) {
            Log.i("ScreenCapture", "initProjection: replacing existing projection")
            release()
        }
        try {
            val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = mgr.getMediaProjection(resultCode, data)
            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.i("ScreenCapture", "MediaProjection stopped by the system")
                    releaseInternal(stopProjection = false)
                    onProjectionStopped?.invoke()
                    ObeliskSocket.send(Protocol.error(
                        "Screen sharing stopped on the phone. Press Start Mirroring to share again."
                    ))
                }
            }
            projection.registerCallback(callback, handlerForCallbacks())
            projectionCallback = callback
            mediaProjection = projection
        } catch (e: Exception) {
            Log.e("ScreenCapture", "initProjection failed: ${e.message}")
            ObeliskSocket.send(Protocol.error("Could not obtain screen capture permission: ${e.message}"))
        }
    }

    private fun handlerForCallbacks(): Handler {
        return Handler(context.mainLooper)
    }

    fun start(
        pcIp: String? = null,
        codec: String? = null,
        transferId: String? = null,
        tcpPort: Int = 0
    ) {
        val projection = mediaProjection ?: run {
            Log.w("ScreenCapture", "No MediaProjection - cannot start")
            ObeliskSocket.send(Protocol.error(
                "No screen capture permission on file. Press Start Mirroring to grant screen sharing permission again."
            ))
            return
        }

        val metrics = currentDisplayMetrics() ?: return
        ensureHandlerThread()
        paused = false

        // Prefer zero-copy hardware H.264 over direct raw TCP when negotiated.
        if (codec == "h264" && !pcIp.isNullOrBlank() && !transferId.isNullOrBlank() && tcpPort > 0) {
            stopH264Encoder()
            val prof = h264ProfileFor(qualityMode)
            val (rawW, rawH) = downscaledDimensions(metrics, prof.longEdge)
            val w = H264ScreenEncoder.align16(rawW)
            val h = H264ScreenEncoder.align16(rawH)

            try {
                val encoder = H264ScreenEncoder(
                    pcIp = pcIp,
                    tcpPort = tcpPort,
                    transferId = transferId,
                    initialAutoAdapt = prof.autoAdapt,
                    onUnexpectedStop = { reason ->
                        Log.w("ScreenCapture", "H.264 encoder stopped unexpectedly: $reason")
                        if (h264Encoder != null) {
                            h264Encoder = null
                            h264ModeSnapshot = null
                            virtualDisplay?.surface = null
                        }
                    }
                )
                val surface = encoder.start(w, h, prof.bitrateBps, prof.fps)
                h264Encoder = encoder
                h264ModeSnapshot = qualityMode
                frameWidth = w
                frameHeight = h

                if (virtualDisplay == null) {
                    virtualDisplay = projection.createVirtualDisplay(
                        "ObeliskCapture",
                        w, h, metrics.densityDpi,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        surface, null, handler
                    )
                } else {
                    virtualDisplay?.resize(w, h, metrics.densityDpi)
                    virtualDisplay?.surface = surface
                }

                // Close unused JPEG reader if we switched from JPEG -> H.264.
                imageReader?.close()
                imageReader = null

                registerOrientationListener()
                Log.i("ScreenCapture", "Started H.264 mirroring ${w}x${h} @ ${prof.fps}fps (mode=$qualityMode)")
                return
            } catch (e: Exception) {
                Log.w("ScreenCapture", "H.264 start failed (${e.message}), falling back to JPEG")
                stopH264Encoder()
            }
        }

        // JPEG fallback path.
        stopH264Encoder()

        val (w, h) = downscaledDimensions(metrics, activeProfile().longEdge)
        frameWidth = w
        frameHeight = h

        if (virtualDisplay != null) {
            if (imageReader == null) {
                val reader = ImageReader.newInstance(frameWidth, frameHeight, android.graphics.PixelFormat.RGBA_8888, 4)
                imageReader = reader
                virtualDisplay?.resize(frameWidth, frameHeight, metrics.densityDpi)
                virtualDisplay?.surface = reader.surface
                reader.setOnImageAvailableListener(imageAvailableListener(), handler)
            }
            return
        }

        try {
            val reader = ImageReader.newInstance(frameWidth, frameHeight, android.graphics.PixelFormat.RGBA_8888, 4)
            imageReader = reader

            virtualDisplay = projection.createVirtualDisplay(
                "ObeliskCapture",
                frameWidth, frameHeight, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface, null, handler
            )
        } catch (e: Exception) {
            Log.e("ScreenCapture", "Failed to create virtual display: ${e.message}")
            ObeliskSocket.send(Protocol.error(
                "Screen capture permission expired. Press Start Mirroring to grant screen sharing permission again."
            ))
            stop()
            return
        }

        imageReader!!.setOnImageAvailableListener(imageAvailableListener(), handler)
        registerOrientationListener()
    }

    private fun ensureHandlerThread() {
        if (handlerThread == null || handler == null) {
            handlerThread = HandlerThread("RuneScreenCapture").also { it.start() }
            handler = Handler(handlerThread!!.looper)
        }
    }

    private fun stopH264Encoder() {
        val enc = h264Encoder
        h264Encoder = null
        h264ModeSnapshot = null
        enc?.stop()
    }

    /**
     * Android doesn't automatically resize an existing VirtualDisplay when
     * the screen rotates. It just keeps compositing the new, differently
     * shaped screen into the old fixed-size capture. That's the small
     * letterboxed rectangle this fix addresses. VirtualDisplay.resize()
     * plus swapping in a new-sized ImageReader is the correct way to
     * handle this. Crucially, it avoids ever calling createVirtualDisplay()
     * again, which Android 14+ forbids doing twice on the same
     * MediaProjection.
     */
    private fun registerOrientationListener() {
        if (displayListener != null) return // already watching

        displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {}
            override fun onDisplayChanged(displayId: Int) {
                if (displayId != android.view.Display.DEFAULT_DISPLAY) return
                handleOrientationChange()
            }
        }
        displayListener = listener
        displayManager?.registerDisplayListener(listener, handler)
    }

    private fun handleOrientationChange() {
        resizeCaptureIfNeeded()
    }

    private fun resizeCaptureIfNeeded() {
        if (virtualDisplay == null) return // not currently capturing
        val metrics = currentDisplayMetrics() ?: return

        val enc = h264Encoder
        if (enc != null) {
            val prof = h264ProfileFor(qualityMode)
            val (rawW, rawH) = downscaledDimensions(metrics, prof.longEdge)
            val newW = H264ScreenEncoder.align16(rawW)
            val newH = H264ScreenEncoder.align16(rawH)
            if (newW == frameWidth && newH == frameHeight && h264ModeSnapshot == qualityMode) return

            try {
                val newSurface = enc.reconfigure(newW, newH, prof.bitrateBps, prof.fps, prof.autoAdapt)
                frameWidth = newW
                frameHeight = newH
                h264ModeSnapshot = qualityMode
                virtualDisplay?.resize(newW, newH, metrics.densityDpi)
                virtualDisplay?.surface = newSurface
                Log.i("ScreenCapture", "Resized H.264 capture to ${newW}x${newH} (mode=$qualityMode)")
            } catch (e: Exception) {
                Log.e("ScreenCapture", "Failed to resize H.264 capture: ${e.message}")
            }
            return
        }

        val targetLongEdge = activeProfile().longEdge
        val (newWidth, newHeight) = downscaledDimensions(metrics, targetLongEdge)

        if (newWidth == frameWidth && newHeight == frameHeight) return // no real change

        try {
            val oldReader = imageReader
            val newReader = ImageReader.newInstance(newWidth, newHeight, android.graphics.PixelFormat.RGBA_8888, 4)

            frameWidth = newWidth
            frameHeight = newHeight

            virtualDisplay?.resize(newWidth, newHeight, metrics.densityDpi)
            virtualDisplay?.surface = newReader.surface
            newReader.setOnImageAvailableListener(imageAvailableListener(), handler)

            imageReader = newReader
            oldReader?.close()

            Log.i("ScreenCapture", "Resized capture to ${newWidth}x$newHeight (mode=$qualityMode, tier=$autoTier)")
        } catch (e: Exception) {
            Log.e("ScreenCapture", "Failed to resize capture: ${e.message}")
        }
    }

    private fun currentDisplayMetrics(): DisplayMetrics? {
        return try {
            val metrics = DisplayMetrics()
            // IMPORTANT: WindowManager#defaultDisplay throws
            // UnsupportedOperationException when called from a non-visual
            // context (a Service, as opposed to an Activity) on Android 11+.
            // DisplayManager isn't subject to that restriction.
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            val display = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY)
            @Suppress("DEPRECATION")
            display.getRealMetrics(metrics)
            metrics
        } catch (e: Exception) {
            Log.e("ScreenCapture", "Failed to read display metrics: ${e.message}")
            ObeliskSocket.send(Protocol.error("Screen capture failed to start: ${e.message}"))
            null
        }
    }

    private fun downscaledDimensions(metrics: DisplayMetrics, targetLongEdge: Int): Pair<Int, Int> {
        val longEdge = maxOf(metrics.widthPixels, metrics.heightPixels).coerceAtLeast(1)
        val scale = (targetLongEdge.toFloat() / longEdge.toFloat()).coerceAtMost(1f)
        val w = ((metrics.widthPixels * scale).toInt() and 1.inv()).coerceAtLeast(2)
        val h = ((metrics.heightPixels * scale).toInt() and 1.inv()).coerceAtLeast(2)
        return w to h
    }

    private fun imageAvailableListener(): ImageReader.OnImageAvailableListener {
        return ImageReader.OnImageAvailableListener { reader ->
            processAvailableFrame(reader)
        }
    }

    private fun processAvailableFrame(reader: ImageReader) {
        if (paused) {
            reader.acquireLatestImage()?.close()
            return
        }
        val now = System.currentTimeMillis()
        val transferActive = ObeliskState.transferProgress.value != null
        val profile = activeProfile()
        val effectiveIntervalMs = if (transferActive) TRANSFER_THROTTLE_INTERVAL_MS else profile.minFrameIntervalMs
        val effectiveMaxPending = if (transferActive) TRANSFER_MAX_PENDING_BYTES else profile.maxPendingBytes
        val pending = ObeliskSocket.pendingBytes()

        if (pending > effectiveMaxPending) {
            // Socket write queue is backed up; drop this frame instead of
            // building up latency in the WebSocket send buffer, and re-check
            // shortly in case this was the final frame on screen.
            reader.acquireLatestImage()?.close()
            if (!transferActive && qualityMode == QualityMode.AUTO) {
                backpressureStreak++
                cleanFrameStreak = 0
                if (backpressureStreak >= 3 &&
                    now - lastTierChangeAt >= 800L &&
                    autoTier < AUTO_TIERS.lastIndex
                ) {
                    autoTier++
                    backpressureStreak = 0
                    cleanFrameStreak = 0
                    lastTierChangeAt = now
                    Log.i("ScreenCapture", "Auto-downgraded mirroring tier -> $autoTier (${activeProfile().longEdge}px)")
                    resizeCaptureIfNeeded()
                }
            }
            scheduleDrain(reader, effectiveIntervalMs)
            return
        }
        val elapsed = now - lastSentAt
        if (elapsed < effectiveIntervalMs) {
            scheduleDrain(reader, effectiveIntervalMs - elapsed)
            return
        }
        val image = reader.acquireLatestImage() ?: return
        try {
            lastSentAt = now
            val bitmap = imageToBitmap(image)
            val jpegQuality = if (transferActive) TRANSFER_JPEG_QUALITY else profile.jpegQuality
            sendFrame(bitmap, jpegQuality)
            if (bitmap !== reusableBitmap) {
                bitmap.recycle()
            }

            if (!transferActive && qualityMode == QualityMode.AUTO) {
                val postPending = ObeliskSocket.pendingBytes()
                if (postPending < 24 * 1024L) {
                    cleanFrameStreak++
                    backpressureStreak = 0
                    if (cleanFrameStreak >= 45 &&
                        now - lastTierChangeAt >= 4000L &&
                        autoTier > 0
                    ) {
                        autoTier--
                        backpressureStreak = 0
                        cleanFrameStreak = 0
                        lastTierChangeAt = now
                        Log.i("ScreenCapture", "Auto-upgraded mirroring tier -> $autoTier (${activeProfile().longEdge}px)")
                        resizeCaptureIfNeeded()
                    }
                } else if (postPending > profile.maxPendingBytes) {
                    backpressureStreak++
                    cleanFrameStreak = 0
                }
            }
        } catch (e: Exception) {
            Log.e("ScreenCapture", "frame error: ${e.message}")
        } finally {
            image.close()
        }
    }

    private fun scheduleDrain(reader: ImageReader, delayMs: Long) {
        if (drainScheduled || paused) return
        val h = handler ?: return
        drainScheduled = true
        h.postDelayed({
            drainScheduled = false
            if (!paused && imageReader === reader) {
                processAvailableFrame(reader)
            }
        }, delayMs.coerceAtLeast(5L))
    }

    /** Pauses frame delivery without tearing down the virtual display, since
     * Android 14+ forbids ever calling createVirtualDisplay() again on the
     * same MediaProjection instance. */
    fun stop() {
        paused = true
        if (h264Encoder != null) {
            virtualDisplay?.surface = null
            stopH264Encoder()
        }
    }

    /** Fully tears down the current capture session — call on disconnect or when switching sources. */
    fun release() {
        releaseInternal(stopProjection = true)
    }

    private fun releaseInternal(stopProjection: Boolean) {
        paused = true
        autoTier = 0
        backpressureStreak = 0
        cleanFrameStreak = 0
        lastTierChangeAt = 0L
        virtualDisplay?.surface = null
        stopH264Encoder()
        displayListener?.let { displayManager?.unregisterDisplayListener(it) }
        displayListener = null
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        reusableBitmap?.recycle()
        reusableBitmap = null
        handlerThread?.quitSafely()
        handlerThread = null
        handler = null
        val cb = projectionCallback
        projectionCallback = null
        val projection = mediaProjection
        mediaProjection = null
        if (cb != null) {
            projection?.unregisterCallback(cb)
        }
        if (stopProjection) {
            projection?.stop()
        }
    }

    private fun imageToBitmap(image: android.media.Image): Bitmap {
        val plane = image.planes[0]
        val buffer = plane.buffer
        buffer.rewind()
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * frameWidth
        val paddedWidth = frameWidth + rowPadding / pixelStride

        var bitmap = reusableBitmap
        if (bitmap == null || bitmap.isRecycled || bitmap.width != paddedWidth || bitmap.height != frameHeight) {
            bitmap?.recycle()
            bitmap = createBitmap(paddedWidth, frameHeight)
            reusableBitmap = bitmap
        }
        bitmap.copyPixelsFromBuffer(buffer)
        return if (bitmap.width != frameWidth) {
            Bitmap.createBitmap(bitmap, 0, 0, frameWidth, frameHeight)
        } else bitmap
    }

    private fun sendFrame(bitmap: Bitmap, jpegQuality: Int) {
        jpegStream.reset()
        bitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, jpegStream)
        ObeliskSocket.sendBinary(jpegStream.toByteArray())
    }
}