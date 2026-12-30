package com.sorcerer.obelisk.capture

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Surface
import com.sorcerer.obelisk.ObeliskState
import java.io.BufferedOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hardware H.264 (video/avc) zero-copy Surface encoder streaming length-prefixed
 * Annex-B frames directly over raw TCP to Desktop's libavcodec decoder.
 */
class H264ScreenEncoder(
    private val pcIp: String,
    private val tcpPort: Int,
    private val transferId: String,
    initialAutoAdapt: Boolean,
    private val onUnexpectedStop: (String) -> Unit
) {

    companion object {
        private const val TAG = "H264ScreenEncoder"
        private const val CONNECT_TIMEOUT_MS = 8000
        private const val DEQUEUE_TIMEOUT_US = 50_000L
        private const val TRANSFER_THROTTLE_BITRATE = 600_000
        private val AUTO_BITRATE_TIERS = intArrayOf(
            6_000_000,
            3_500_000,
            1_800_000,
            1_000_000
        )

        fun align16(value: Int): Int = (value and 15.inv()).coerceAtLeast(160)
    }

    private val running = AtomicBoolean(false)
    private val codecLock = Any()

    @Volatile private var codec: MediaCodec? = null
    @Volatile private var inputSurface: Surface? = null
    @Volatile private var socket: Socket? = null
    @Volatile private var workerThread: Thread? = null

    @Volatile private var targetBitrateBps: Int = 6_000_000
    @Volatile private var autoAdapt: Boolean = initialAutoAdapt
    @Volatile private var currentBitrateBps: Int = 6_000_000
    @Volatile private var spsPps: ByteArray? = null
    @Volatile private var sentConfigForCurrentCodec: Boolean = false

    fun start(width: Int, height: Int, bitrateBps: Int, fps: Int): Surface {
        val w = align16(width)
        val h = align16(height)
        targetBitrateBps = bitrateBps
        currentBitrateBps = bitrateBps

        val surface: Surface
        synchronized(codecLock) {
            val pair = createAndStartCodec(w, h, bitrateBps, fps)
            codec = pair.first
            inputSurface = pair.second
            spsPps = null
            sentConfigForCurrentCodec = false
            surface = pair.second
        }

        running.set(true)
        workerThread = Thread({ runStreamLoop() }, "ObeliskH264Encoder").apply {
            isDaemon = true
            start()
        }
        return surface
    }

    fun reconfigure(width: Int, height: Int, bitrateBps: Int, fps: Int, newAutoAdapt: Boolean): Surface {
        val w = align16(width)
        val h = align16(height)
        autoAdapt = newAutoAdapt
        targetBitrateBps = bitrateBps
        currentBitrateBps = bitrateBps

        synchronized(codecLock) {
            val oldCodec = codec
            val oldSurface = inputSurface
            val pair = createAndStartCodec(w, h, bitrateBps, fps)
            codec = pair.first
            inputSurface = pair.second
            spsPps = null
            sentConfigForCurrentCodec = false

            runCatching { oldCodec?.stop() }
            runCatching { oldCodec?.release() }
            runCatching { oldSurface?.release() }

            Log.i(TAG, "Reconfigured H.264 encoder to ${w}x${h} @ ${fps}fps, ${bitrateBps / 1000} kbps (auto=$newAutoAdapt)")
            return pair.second
        }
    }

    fun updateTargetBitrate(bitrateBps: Int, newAutoAdapt: Boolean) {
        autoAdapt = newAutoAdapt
        targetBitrateBps = bitrateBps
        if (ObeliskState.transferProgress.value == null) {
            applyBitrate(bitrateBps)
        }
    }

    fun stop() {
        if (!running.getAndSet(false)) {
            releaseCodec()
            return
        }
        runCatching { socket?.close() }
        val t = workerThread
        workerThread = null
        if (t != null && t !== Thread.currentThread()) {
            runCatching { t.join(350L) }
        }
        releaseCodec()
    }

    private fun createAndStartCodec(width: Int, height: Int, bitrateBps: Int, fps: Int): Pair<MediaCodec, Surface> {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching { setInteger(MediaFormat.KEY_LOW_LATENCY, 1) }
            }
        }

        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        enc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = enc.createInputSurface()
        enc.start()
        return enc to surface
    }

    private fun applyBitrate(bitrateBps: Int) {
        if (bitrateBps == currentBitrateBps) return
        currentBitrateBps = bitrateBps
        val bundle = Bundle().apply {
            putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bitrateBps)
        }
        synchronized(codecLock) {
            runCatching { codec?.setParameters(bundle) }
        }
    }

    private fun releaseCodec() {
        synchronized(codecLock) {
            val c = codec
            val s = inputSurface
            codec = null
            inputSurface = null
            spsPps = null
            runCatching { c?.stop() }
            runCatching { c?.release() }
            runCatching { s?.release() }
        }
    }

    private fun runStreamLoop() {
        val s = Socket()
        socket = s
        var errorMessage: String? = null
        try {
            s.tcpNoDelay = true
            s.connect(InetSocketAddress(pcIp, tcpPort), CONNECT_TIMEOUT_MS)

            val rawOut = s.getOutputStream()
            rawOut.write("$transferId\n".toByteArray(Charsets.UTF_8))
            rawOut.flush()

            val out = BufferedOutputStream(rawOut, 65536)
            val bufferInfo = MediaCodec.BufferInfo()
            val lenHeader = ByteArray(4)

            var autoTier = 0
            var slowWriteStreak = 0
            var fastWriteStreak = 0
            var lastTierChangeAt = 0L
            var wasTransferActive = false

            Log.i(TAG, "H.264 stream connected to $pcIp:$tcpPort")

            while (running.get()) {
                val transferActive = ObeliskState.transferProgress.value != null
                if (transferActive != wasTransferActive) {
                    wasTransferActive = transferActive
                    if (transferActive) {
                        applyBitrate(TRANSFER_THROTTLE_BITRATE)
                    } else {
                        val restore = if (autoAdapt) AUTO_BITRATE_TIERS[autoTier] else targetBitrateBps
                        applyBitrate(restore)
                    }
                }

                val enc = synchronized(codecLock) { codec }
                if (enc == null) {
                    Thread.sleep(15L)
                    continue
                }

                val outIndex = try {
                    enc.dequeueOutputBuffer(bufferInfo, DEQUEUE_TIMEOUT_US)
                } catch (e: IllegalStateException) {
                    // Codec was swapped by reconfigure().
                    continue
                }

                if (outIndex < 0) continue

                try {
                    val outBuf: ByteBuffer = enc.getOutputBuffer(outIndex) ?: continue
                    if (bufferInfo.size <= 0) continue

                    outBuf.position(bufferInfo.offset)
                    outBuf.limit(bufferInfo.offset + bufferInfo.size)

                    val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    val isKeyFrame = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0

                    if (isConfig) {
                        val cfg = ByteArray(bufferInfo.size)
                        outBuf.get(cfg)
                        spsPps = cfg
                        continue
                    }

                    val frameBytes = ByteArray(bufferInfo.size)
                    outBuf.get(frameBytes)

                    val cfg = spsPps
                    val writeStart = System.currentTimeMillis()
                    if ((isKeyFrame || !sentConfigForCurrentCodec) && cfg != null) {
                        val totalLen = cfg.size + frameBytes.size
                        writeIntBE(lenHeader, totalLen)
                        out.write(lenHeader)
                        out.write(cfg)
                        out.write(frameBytes)
                        sentConfigForCurrentCodec = true
                    } else {
                        writeIntBE(lenHeader, frameBytes.size)
                        out.write(lenHeader)
                        out.write(frameBytes)
                    }
                    out.flush()
                    val writeMs = System.currentTimeMillis() - writeStart

                    if (!transferActive && autoAdapt) {
                        val now = System.currentTimeMillis()
                        if (writeMs > 25L) {
                            slowWriteStreak++
                            fastWriteStreak = 0
                            if (slowWriteStreak >= 3 &&
                                now - lastTierChangeAt >= 1000L &&
                                autoTier < AUTO_BITRATE_TIERS.lastIndex
                            ) {
                                autoTier++
                                slowWriteStreak = 0
                                fastWriteStreak = 0
                                lastTierChangeAt = now
                                val nextBps = AUTO_BITRATE_TIERS[autoTier]
                                Log.i(TAG, "H.264 auto-downgraded bitrate -> ${nextBps / 1000} kbps (write=${writeMs}ms)")
                                applyBitrate(nextBps)
                            }
                        } else if (writeMs < 8L) {
                            fastWriteStreak++
                            slowWriteStreak = 0
                            if (fastWriteStreak >= 120 &&
                                now - lastTierChangeAt >= 4000L &&
                                autoTier > 0
                            ) {
                                autoTier--
                                slowWriteStreak = 0
                                fastWriteStreak = 0
                                lastTierChangeAt = now
                                val nextBps = AUTO_BITRATE_TIERS[autoTier]
                                Log.i(TAG, "H.264 auto-upgraded bitrate -> ${nextBps / 1000} kbps")
                                applyBitrate(nextBps)
                            }
                        }
                    }
                } finally {
                    runCatching { enc.releaseOutputBuffer(outIndex, false) }
                }
            }
        } catch (e: Exception) {
            if (running.get()) {
                errorMessage = e.message ?: "H.264 stream closed"
                Log.e(TAG, "H.264 stream error: $errorMessage")
            }
        } finally {
            runCatching { s.close() }
            if (socket === s) socket = null
            val wasRunning = running.getAndSet(false)
            releaseCodec()
            if (wasRunning && errorMessage != null) {
                onUnexpectedStop(errorMessage)
            }
        }
    }

    private fun writeIntBE(dst: ByteArray, value: Int) {
        dst[0] = ((value ushr 24) and 0xFF).toByte()
        dst[1] = ((value ushr 16) and 0xFF).toByte()
        dst[2] = ((value ushr 8) and 0xFF).toByte()
        dst[3] = (value and 0xFF).toByte()
    }
}
