package com.sorcerer.obelisk.input

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.sorcerer.obelisk.net.ObeliskSocket
import com.sorcerer.obelisk.net.Protocol
import org.json.JSONObject

/**
 * Injects touch gestures, scrolling, global navigation actions, and text input
 * sent from the Desktop Screen chamber while mirroring — no root or ADB needed.
 * Enabled explicitly by the user under Android Accessibility settings (Rites tab).
 */
class ObeliskInputService : AccessibilityService() {

    companion object {
        private const val TAG = "ObeliskInputService"

        @Volatile
        var instance: ObeliskInputService? = null
            private set

        private val mainHandler = Handler(Looper.getMainLooper())

        fun isRunning(): Boolean = instance != null

        fun dispatch(json: JSONObject): Boolean {
            val svc = instance ?: return false
            mainHandler.post {
                val active = instance ?: return@post
                if (active === svc) {
                    active.handleInput(json)
                }
            }
            return true
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.i(TAG, "Remote control AccessibilityService connected")
        if (ObeliskSocket.isConnected) {
            ObeliskSocket.send(Protocol.inputStatus(true))
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Event stream intentionally unused; service only performs user-initiated gestures.
    }

    override fun onInterrupt() {
        // No continuous feedback to interrupt.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) {
            instance = null
            if (ObeliskSocket.isConnected) {
                ObeliskSocket.send(Protocol.inputStatus(false))
            }
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
            if (ObeliskSocket.isConnected) {
                ObeliskSocket.send(Protocol.inputStatus(false))
            }
        }
        super.onDestroy()
    }

    private fun displaySize(): Pair<Float, Float> {
        val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val display = dm.getDisplay(Display.DEFAULT_DISPLAY)
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        display.getRealMetrics(metrics)
        return metrics.widthPixels.toFloat().coerceAtLeast(1f) to
            metrics.heightPixels.toFloat().coerceAtLeast(1f)
    }

    private fun handleInput(json: JSONObject) {
        try {
            when (json.optString("action")) {
                "tap" -> {
                    val (w, h) = displaySize()
                    val px = (json.optDouble("x", 0.5).toFloat().coerceIn(0f, 1f)) * (w - 1f)
                    val py = (json.optDouble("y", 0.5).toFloat().coerceIn(0f, 1f)) * (h - 1f)
                    val duration = json.optLong("durationMs", 45L).coerceIn(30L, 2000L)
                    performTap(px, py, duration)
                }
                "swipe" -> {
                    val (w, h) = displaySize()
                    val x1 = (json.optDouble("x1", 0.5).toFloat().coerceIn(0f, 1f)) * (w - 1f)
                    val y1 = (json.optDouble("y1", 0.5).toFloat().coerceIn(0f, 1f)) * (h - 1f)
                    val x2 = (json.optDouble("x2", 0.5).toFloat().coerceIn(0f, 1f)) * (w - 1f)
                    val y2 = (json.optDouble("y2", 0.5).toFloat().coerceIn(0f, 1f)) * (h - 1f)
                    val duration = json.optLong("durationMs", 200L).coerceIn(60L, 1500L)
                    performSwipe(x1, y1, x2, y2, duration)
                }
                "scroll" -> {
                    val (w, h) = displaySize()
                    val px = (json.optDouble("x", 0.5).toFloat().coerceIn(0f, 1f)) * (w - 1f)
                    val py = (json.optDouble("y", 0.5).toFloat().coerceIn(0f, 1f)) * (h - 1f)
                    val dx = json.optDouble("dx", 0.0).toFloat()
                    val dy = json.optDouble("dy", 0.0).toFloat()
                    performScroll(w, h, px, py, dx, dy)
                }
                "nav" -> performNav(json.optString("key"))
                "text" -> injectText(json.optString("text", ""))
                "key" -> performKey(json.optString("key"))
            }
        } catch (e: Exception) {
            Log.w(TAG, "Input injection failed: ${e.message}")
        }
    }

    private fun performTap(x: Float, y: Float, durationMs: Long) {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun performSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun performScroll(w: Float, h: Float, cx: Float, cy: Float, dx: Float, dy: Float) {
        val spanY = h * 0.24f
        val spanX = w * 0.24f
        val pad = 4f
        val (x1, y1, x2, y2) = if (kotlin.math.abs(dy) >= kotlin.math.abs(dx)) {
            val dir = if (dy >= 0f) 1f else -1f
            val sy = (cy - dir * spanY * 0.5f).coerceIn(pad, h - pad)
            val ey = (cy + dir * spanY * 0.5f).coerceIn(pad, h - pad)
            listOf(cx.coerceIn(pad, w - pad), sy, cx.coerceIn(pad, w - pad), ey)
        } else {
            val dir = if (dx >= 0f) 1f else -1f
            val sx = (cx - dir * spanX * 0.5f).coerceIn(pad, w - pad)
            val ex = (cx + dir * spanX * 0.5f).coerceIn(pad, w - pad)
            listOf(sx, cy.coerceIn(pad, h - pad), ex, cy.coerceIn(pad, h - pad))
        }
        if (x1 == x2 && y1 == y2) return
        performSwipe(x1, y1, x2, y2, 140L)
    }

    private fun performNav(key: String) {
        val action = when (key) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "lock" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_LOCK_SCREEN else return
            else -> return
        }
        performGlobalAction(action)
    }

    private fun injectText(insert: String) {
        if (insert.isEmpty()) return
        val node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return
        try {
            val existing = if (node.isShowingHintText) "" else (node.text?.toString().orEmpty())
            val rawStart = node.textSelectionStart
            val rawEnd = node.textSelectionEnd
            val start = if (rawStart in 0..existing.length) rawStart else existing.length
            val end = if (rawEnd in start..existing.length) rawEnd else start
            val updated = existing.substring(0, start) + insert + existing.substring(end)
            val newCursor = start + insert.length
            setNodeText(node, updated, newCursor)
        } finally {
            recycleCompat(node)
        }
    }

    private fun performKey(key: String) {
        val node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return
        try {
            when (key) {
                "backspace" -> {
                    if (node.isShowingHintText) return
                    val existing = node.text?.toString().orEmpty()
                    if (existing.isEmpty()) return
                    val rawStart = node.textSelectionStart
                    val rawEnd = node.textSelectionEnd
                    val start = if (rawStart in 0..existing.length) rawStart else existing.length
                    val end = if (rawEnd in start..existing.length) rawEnd else start
                    val (updated, newCursor) = if (end > start) {
                        existing.removeRange(start, end) to start
                    } else if (start > 0) {
                        existing.removeRange(start - 1, start) to (start - 1)
                    } else {
                        return
                    }
                    setNodeText(node, updated, newCursor)
                }
                "enter" -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        val handled = node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                        if (handled) return
                    }
                    if (node.isMultiLine) {
                        val existing = if (node.isShowingHintText) "" else (node.text?.toString().orEmpty())
                        val rawStart = node.textSelectionStart
                        val start = if (rawStart in 0..existing.length) rawStart else existing.length
                        val rawEnd = node.textSelectionEnd
                        val end = if (rawEnd in start..existing.length) rawEnd else start
                        setNodeText(node, existing.substring(0, start) + "\n" + existing.substring(end), start + 1)
                    }
                }
            }
        } finally {
            recycleCompat(node)
        }
    }

    private fun setNodeText(node: AccessibilityNodeInfo, text: String, cursor: Int) {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        val sel = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor)
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
    }

    private fun recycleCompat(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            @Suppress("DEPRECATION")
            node.recycle()
        }
    }
}
