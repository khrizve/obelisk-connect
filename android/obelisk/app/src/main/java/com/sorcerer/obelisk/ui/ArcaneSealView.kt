package com.sorcerer.obelisk.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import com.sorcerer.obelisk.LinkStatus
import com.sorcerer.obelisk.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class ArcaneSealView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onTapToBind: (() -> Unit)? = null
    var onSeverTriggered: (() -> Unit)? = null
    var onSeverProgressChanged: ((Float) -> Unit)? = null

    private val colorVoid = ContextCompat.getColor(context, R.color.rune_void)
    private val colorAbyss = ContextCompat.getColor(context, R.color.rune_abyss)
    private val colorBorder = ContextCompat.getColor(context, R.color.rune_panel_border)
    private val colorArcane = ContextCompat.getColor(context, R.color.rune_arcane)
    private val colorArcaneBright = ContextCompat.getColor(context, R.color.rune_arcane_bright)
    private val colorGold = ContextCompat.getColor(context, R.color.rune_gold)
    private val colorGoldBright = ContextCompat.getColor(context, R.color.rune_gold_bright)
    private val colorSuccess = ContextCompat.getColor(context, R.color.rune_success)
    private val colorBlood = ContextCompat.getColor(context, R.color.rune_blood)
    private val colorEmber = ContextCompat.getColor(context, R.color.rune_ember)
    private val colorMuted = ContextCompat.getColor(context, R.color.rune_text_muted)

    private val density = resources.displayMetrics.density

    private var status: LinkStatus = LinkStatus.DISCONNECTED
    private var severProgress: Float = 0f
    private var timeSec: Float = 0f
    private var outerAngle: Float = 0f
    private var innerAngle: Float = 0f
    private var pressScale: Float = 1f
    private var shockwaveProgress: Float = 1f
    private var shockwaveColor: Int = colorGoldBright
    private var isHoldingSever: Boolean = false
    private var isTapPressed: Boolean = false
    private var lastHapticStage: Int = 0
    private var lastFrameMs: Long = 0L
    private var tickerRunning: Boolean = false
    private var isHostVisible: Boolean = true

    // Cached dimensions and shaders to keep onDraw allocation-free
    private var cx: Float = 0f
    private var cy: Float = 0f
    private var maxR: Float = 0f
    private var outerR: Float = 0f
    private var innerR: Float = 0f
    private var coreR: Float = 0f
    private var progressR: Float = 0f
    private var lastGlowColor: Int = 0
    private var lastGlowAlpha: Float = -1f

    // Pre-allocated drawing objects
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val coreFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val coreStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }
    private val outerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 6f * density), 0f)
    }
    private val runeNodePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val innerArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val tipDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val severTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.5f * density
    }
    private val severArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.5f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val shockwavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val emberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val monolithFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val monolithStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
        strokeJoin = Paint.Join.ROUND
    }
    private val monolithVeinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
    }

    private val innerArcRect = RectF()
    private val progressRect = RectF()
    private val monolithPath = Path()
    private val diamondPath = Path()
    private val glowColors = IntArray(3)
    private val glowStops = floatArrayOf(0f, 0.55f, 1f)

    // Pre-allocated ember particle state (14 particles)
    private val emberCount = 14
    private val emberAngleOffset = FloatArray(emberCount)
    private val emberSpeed = FloatArray(emberCount)
    private val emberPhase = FloatArray(emberCount)
    private val emberSize = FloatArray(emberCount)

    private var severAnimator: ValueAnimator? = null
    private var scaleAnimator: ValueAnimator? = null
    private var shockwaveAnimator: ValueAnimator? = null

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!tickerRunning) return
            val now = android.os.SystemClock.uptimeMillis()
            val dt = ((now - lastFrameMs).coerceIn(0L, 50L)) / 1000f
            lastFrameMs = now

            timeSec += dt
            val outerSpeed = when (status) {
                LinkStatus.DISCONNECTED -> 10f
                LinkStatus.CONNECTING -> 78f
                LinkStatus.CONNECTED -> 18f + severProgress * 55f
            }
            val innerSpeed = when (status) {
                LinkStatus.DISCONNECTED -> -14f
                LinkStatus.CONNECTING -> -112f
                LinkStatus.CONNECTED -> -28f - severProgress * 70f
            }
            outerAngle = (outerAngle + outerSpeed * dt) % 360f
            innerAngle = (innerAngle + innerSpeed * dt) % 360f

            invalidate()
            postOnAnimation(this)
        }
    }

    init {
        isClickable = true
        isFocusable = true
        for (i in 0 until emberCount) {
            emberAngleOffset[i] = (i * (2f * PI.toFloat() / emberCount)) + (i % 3) * 0.19f
            emberSpeed[i] = 0.22f + (i % 5) * 0.06f
            emberPhase[i] = (i * 0.37f) % 1f
            emberSize[i] = (1.6f + (i % 3) * 0.85f) * density
        }
    }

    fun setStatus(newStatus: LinkStatus) {
        if (status == newStatus) return
        val previous = status
        status = newStatus
        if (newStatus != LinkStatus.CONNECTED) {
            cancelSeverHold(immediate = true)
        }
        if (newStatus == LinkStatus.CONNECTED && previous != LinkStatus.CONNECTED) {
            triggerShockwave(colorSuccess)
            performHapticPulse(strong = true)
        } else if (newStatus == LinkStatus.DISCONNECTED && previous == LinkStatus.CONNECTED) {
            triggerShockwave(colorBlood)
        }
        invalidate()
    }

    fun setHostVisible(visible: Boolean) {
        isHostVisible = visible
        if (visible && isAttachedToWindow && visibility == VISIBLE) {
            startTicker()
        } else {
            stopTicker()
            if (!visible) cancelSeverHold(immediate = true)
        }
    }

    fun startExternalSeverHold() {
        if (status != LinkStatus.CONNECTED) return
        beginSeverHold()
    }

    fun cancelExternalSeverHold() {
        cancelSeverHold(immediate = false)
    }

    fun pulseTransfer(outgoing: Boolean) {
        triggerShockwave(if (outgoing) colorGoldBright else colorArcaneBright)
        performHapticPulse(strong = false)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cx = w * 0.5f
        cy = h * 0.5f
        maxR = min(w, h) * 0.5f
        outerR = maxR * 0.78f
        progressR = maxR * 0.85f
        innerR = maxR * 0.62f
        coreR = maxR * 0.41f

        innerArcRect.set(cx - innerR, cy - innerR, cx + innerR, cy + innerR)
        progressRect.set(cx - progressR, cy - progressR, cx + progressR, cy + progressR)

        // Faceted obelisk monolith centered at (0, 0) for clean transform
        val mh = coreR * 1.18f
        val mw = coreR * 0.44f
        monolithPath.reset()
        monolithPath.moveTo(0f, -mh * 0.58f)
        monolithPath.lineTo(mw * 0.52f, -mh * 0.24f)
        monolithPath.lineTo(mw * 0.36f, mh * 0.48f)
        monolithPath.lineTo(-mw * 0.36f, mh * 0.48f)
        monolithPath.lineTo(-mw * 0.52f, -mh * 0.24f)
        monolithPath.close()

        val ds = 3.6f * density
        diamondPath.reset()
        diamondPath.moveTo(0f, -ds)
        diamondPath.lineTo(ds * 0.72f, 0f)
        diamondPath.lineTo(0f, ds)
        diamondPath.lineTo(-ds * 0.72f, 0f)
        diamondPath.close()

        lastGlowAlpha = -1f
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (visibility == VISIBLE && isHostVisible) {
            startTicker()
        }
    }

    override fun onDetachedFromWindow() {
        stopTicker()
        severAnimator?.cancel()
        scaleAnimator?.cancel()
        shockwaveAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && isAttachedToWindow && isHostVisible) {
            startTicker()
        } else {
            stopTicker()
            if (visibility != VISIBLE) cancelSeverHold(immediate = true)
        }
    }

    private fun startTicker() {
        if (tickerRunning) return
        tickerRunning = true
        lastFrameMs = android.os.SystemClock.uptimeMillis()
        postOnAnimation(frameRunnable)
    }

    private fun stopTicker() {
        tickerRunning = false
        removeCallbacks(frameRunnable)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                when (status) {
                    LinkStatus.DISCONNECTED -> {
                        isTapPressed = true
                        animateScale(0.94f, 110L)
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    }
                    LinkStatus.CONNECTED -> {
                        beginSeverHold()
                    }
                    LinkStatus.CONNECTING -> {
                        animateScale(0.97f, 110L)
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                animateScale(1f, 180L)
                if (status == LinkStatus.DISCONNECTED && isTapPressed) {
                    isTapPressed = false
                    triggerShockwave(colorGoldBright)
                    performClick()
                    onTapToBind?.invoke()
                } else if (status == LinkStatus.CONNECTED) {
                    cancelSeverHold(immediate = false)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                isTapPressed = false
                animateScale(1f, 180L)
                if (status == LinkStatus.CONNECTED) {
                    cancelSeverHold(immediate = false)
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        return super.performClick()
    }

    private fun beginSeverHold() {
        if (isHoldingSever) return
        isHoldingSever = true
        lastHapticStage = 0
        animateScale(0.95f, 180L)
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)

        severAnimator?.cancel()
        val start = severProgress
        val remaining = ((1f - start) * 1150f).toLong().coerceAtLeast(100L)
        severAnimator = ValueAnimator.ofFloat(start, 1f).apply {
            duration = remaining
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val v = anim.animatedValue as Float
                severProgress = v
                onSeverProgressChanged?.invoke(v)

                val stage = when {
                    v >= 0.66f -> 2
                    v >= 0.33f -> 1
                    else -> 0
                }
                if (stage > lastHapticStage) {
                    lastHapticStage = stage
                    performHapticPulse(strong = false)
                }

                if (v >= 0.999f && isHoldingSever) {
                    isHoldingSever = false
                    severProgress = 0f
                    onSeverProgressChanged?.invoke(0f)
                    animateScale(1f, 220L)
                    triggerShockwave(colorBlood)
                    performHapticPulse(strong = true)
                    onSeverTriggered?.invoke()
                }
                invalidate()
            }
            start()
        }
    }

    private fun cancelSeverHold(immediate: Boolean) {
        isHoldingSever = false
        lastHapticStage = 0
        severAnimator?.cancel()
        severAnimator = null
        animateScale(1f, 200L)
        if (immediate) {
            if (severProgress != 0f) {
                severProgress = 0f
                onSeverProgressChanged?.invoke(0f)
            }
            invalidate()
            return
        }
        if (severProgress <= 0.001f) {
            severProgress = 0f
            onSeverProgressChanged?.invoke(0f)
            return
        }
        val start = severProgress
        severAnimator = ValueAnimator.ofFloat(start, 0f).apply {
            duration = 240L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                severProgress = anim.animatedValue as Float
                onSeverProgressChanged?.invoke(severProgress)
                invalidate()
            }
            start()
        }
    }

    private fun animateScale(target: Float, durationMs: Long) {
        scaleAnimator?.cancel()
        scaleAnimator = ValueAnimator.ofFloat(pressScale, target).apply {
            duration = durationMs
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                pressScale = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun triggerShockwave(color: Int) {
        shockwaveColor = color
        shockwaveAnimator?.cancel()
        shockwaveAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 620L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                shockwaveProgress = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun performHapticPulse(strong: Boolean) {
        val vibrated = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                val v = vm?.defaultVibrator ?: return@runCatching false
                val effect = if (strong) {
                    VibrationEffect.createOneShot(45L, VibrationEffect.DEFAULT_AMPLITUDE)
                } else {
                    VibrationEffect.createOneShot(18L, 120)
                }
                v.vibrate(effect)
                true
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                @Suppress("DEPRECATION")
                val v = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                    ?: return@runCatching false
                val effect = if (strong) {
                    VibrationEffect.createOneShot(45L, VibrationEffect.DEFAULT_AMPLITUDE)
                } else {
                    VibrationEffect.createOneShot(18L, 120)
                }
                v.vibrate(effect)
                true
            } else {
                false
            }
        }.getOrDefault(false)

        if (!vibrated) {
            performHapticFeedback(
                if (strong) HapticFeedbackConstants.LONG_PRESS
                else HapticFeedbackConstants.KEYBOARD_TAP
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (maxR <= 0f) return

        val breathe = 0.5f + 0.5f * sin(timeSec * 2.1f)
        val baseAccent = when (status) {
            LinkStatus.DISCONNECTED -> colorArcane
            LinkStatus.CONNECTING -> blendColors(colorArcaneBright, colorGoldBright, breathe)
            LinkStatus.CONNECTED -> blendColors(colorSuccess, colorBlood, severProgress)
        }
        val secondaryAccent = when (status) {
            LinkStatus.DISCONNECTED -> colorBorder
            LinkStatus.CONNECTING -> colorGoldBright
            LinkStatus.CONNECTED -> blendColors(colorGold, colorEmber, severProgress)
        }
        val glowStrength = when (status) {
            LinkStatus.DISCONNECTED -> 0.16f + breathe * 0.08f
            LinkStatus.CONNECTING -> 0.34f + breathe * 0.18f
            LinkStatus.CONNECTED -> 0.28f + breathe * 0.15f + severProgress * 0.22f
        }

        // 1. Ambient radial glow
        updateGlowShaderIfNeeded(baseAccent, glowStrength)
        canvas.drawCircle(cx, cy, maxR, glowPaint)

        // 2. Expanding shockwave ring
        if (shockwaveProgress < 0.999f) {
            val sr = coreR + (maxR * 0.96f - coreR) * shockwaveProgress
            val sa = ((1f - shockwaveProgress) * 210f).toInt().coerceIn(0, 255)
            shockwavePaint.color = withAlpha(shockwaveColor, sa)
            shockwavePaint.strokeWidth = (4f * (1f - shockwaveProgress) + 1f) * density
            canvas.drawCircle(cx, cy, sr, shockwavePaint)
        }

        // 3. Rising mana embers while bound
        if (status == LinkStatus.CONNECTED) {
            val emberTint = blendColors(colorGoldBright, colorEmber, severProgress)
            for (i in 0 until emberCount) {
                val p = (emberPhase[i] + timeSec * emberSpeed[i]) % 1f
                val ang = emberAngleOffset[i] + sin(timeSec * 0.9f + i) * 0.14f
                val dist = coreR * 0.95f + p * (maxR * 0.56f)
                val ex = cx + cos(ang) * dist
                val ey = cy + sin(ang) * dist - p * 14f * density
                val alpha = (sin(p * PI.toFloat()) * 165f).toInt().coerceIn(0, 255)
                emberPaint.color = withAlpha(if (i % 2 == 0) emberTint else colorSuccess, alpha)
                canvas.drawCircle(ex, ey, emberSize[i] * (0.65f + 0.35f * (1f - p)), emberPaint)
            }
        }

        // Apply subtle press scale to the seal assembly
        canvas.save()
        canvas.scale(pressScale, pressScale, cx, cy)

        // 4. Outer rotating dashed rune ring + 12 etched diamond nodes
        val outerAlpha = when (status) {
            LinkStatus.DISCONNECTED -> 130
            LinkStatus.CONNECTING -> 220
            LinkStatus.CONNECTED -> 190
        }
        outerRingPaint.color = withAlpha(baseAccent, outerAlpha)
        canvas.save()
        canvas.rotate(outerAngle, cx, cy)
        canvas.drawCircle(cx, cy, outerR, outerRingPaint)

        runeNodePaint.color = withAlpha(secondaryAccent, outerAlpha)
        for (i in 0 until 12) {
            canvas.save()
            canvas.rotate(i * 30f, cx, cy)
            canvas.translate(cx, cy - outerR)
            val s = if (i % 3 == 0) 1.25f else 0.72f
            canvas.scale(s, s)
            canvas.drawPath(diamondPath, runeNodePaint)
            canvas.restore()
        }
        canvas.restore()

        // 5. Inner counter-rotating arc ring (3 symmetric sweeping arcs)
        innerArcPaint.color = withAlpha(secondaryAccent, when (status) {
            LinkStatus.DISCONNECTED -> 110
            LinkStatus.CONNECTING -> 235
            LinkStatus.CONNECTED -> 205
        })
        tipDotPaint.color = withAlpha(if (status == LinkStatus.DISCONNECTED) colorArcaneBright else secondaryAccent, 240)
        canvas.save()
        canvas.rotate(innerAngle, cx, cy)
        val arcSweep = if (status == LinkStatus.CONNECTING) 74f else 56f
        for (i in 0 until 3) {
            val startDeg = i * 120f
            canvas.drawArc(innerArcRect, startDeg, arcSweep, false, innerArcPaint)
            val tipRad = Math.toRadians((startDeg + arcSweep).toDouble())
            val tx = cx + (cos(tipRad) * innerR).toFloat()
            val ty = cy + (sin(tipRad) * innerR).toFloat()
            canvas.drawCircle(tx, ty, 3f * density, tipDotPaint)
        }
        canvas.restore()

        // 6. Center medallion + subtle tremor during sever charge
        val shake = if (severProgress > 0.02f) 2f * density * severProgress else 0f
        val sx = if (shake > 0f) sin(timeSec * 52f) * shake else 0f
        val sy = if (shake > 0f) cos(timeSec * 46f) * shake else 0f

        coreFillPaint.color = blendColors(colorAbyss, colorVoid, 0.25f)
        canvas.drawCircle(cx + sx, cy + sy, coreR, coreFillPaint)

        coreStrokePaint.color = withAlpha(baseAccent, when (status) {
            LinkStatus.DISCONNECTED -> 150
            LinkStatus.CONNECTING -> 235
            LinkStatus.CONNECTED -> 240
        })
        canvas.drawCircle(cx + sx, cy + sy, coreR, coreStrokePaint)

        // 7. Faceted obelisk monolith inside medallion
        canvas.save()
        canvas.translate(cx + sx, cy + sy)
        val monolithTone = when (status) {
            LinkStatus.DISCONNECTED -> colorMuted
            LinkStatus.CONNECTING -> colorGoldBright
            LinkStatus.CONNECTED -> blendColors(colorSuccess, colorEmber, severProgress)
        }
        monolithFillPaint.color = withAlpha(monolithTone, if (status == LinkStatus.DISCONNECTED) 58 else 92)
        monolithStrokePaint.color = withAlpha(monolithTone, if (status == LinkStatus.DISCONNECTED) 190 else 250)
        canvas.drawPath(monolithPath, monolithFillPaint)
        canvas.drawPath(monolithPath, monolithStrokePaint)

        // Glowing central energy vein
        val veinTop = -coreR * 0.42f
        val veinBottom = coreR * 0.36f
        monolithVeinPaint.color = withAlpha(
            if (status == LinkStatus.DISCONNECTED) colorArcaneBright else secondaryAccent,
            if (status == LinkStatus.DISCONNECTED) (120 + (breathe * 60).toInt()) else 255
        )
        canvas.drawLine(0f, veinTop, 0f, veinBottom, monolithVeinPaint)
        canvas.restore()

        // 8. Hold-to-Sever crimson progress ring
        if (severProgress > 0.005f) {
            severTrackPaint.color = withAlpha(colorBlood, 60)
            canvas.drawCircle(cx, cy, progressR, severTrackPaint)

            severArcPaint.color = blendColors(colorEmber, colorBlood, severProgress * 0.5f)
            val sweep = 360f * severProgress
            canvas.drawArc(progressRect, -90f, sweep, false, severArcPaint)

            val tipRad = Math.toRadians((-90f + sweep).toDouble())
            val tx = cx + (cos(tipRad) * progressR).toFloat()
            val ty = cy + (sin(tipRad) * progressR).toFloat()
            tipDotPaint.color = colorGoldBright
            canvas.drawCircle(tx, ty, 4f * density, tipDotPaint)
        }

        canvas.restore()
    }

    private fun updateGlowShaderIfNeeded(color: Int, strength: Float) {
        if (color == lastGlowColor && kotlin.math.abs(strength - lastGlowAlpha) < 0.01f) return
        lastGlowColor = color
        lastGlowAlpha = strength
        glowColors[0] = withAlpha(color, (strength * 255f).toInt().coerceIn(0, 255))
        glowColors[1] = withAlpha(color, (strength * 95f).toInt().coerceIn(0, 255))
        glowColors[2] = Color.TRANSPARENT
        glowPaint.shader = RadialGradient(
            cx, cy, maxR,
            glowColors, glowStops,
            Shader.TileMode.CLAMP
        )
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return (color and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)
    }

    private fun blendColors(c1: Int, c2: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        val a = (Color.alpha(c1) + (Color.alpha(c2) - Color.alpha(c1)) * f).toInt()
        val r = (Color.red(c1) + (Color.red(c2) - Color.red(c1)) * f).toInt()
        val g = (Color.green(c1) + (Color.green(c2) - Color.green(c1)) * f).toInt()
        val b = (Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * f).toInt()
        return Color.argb(a, r, g, b)
    }
}
