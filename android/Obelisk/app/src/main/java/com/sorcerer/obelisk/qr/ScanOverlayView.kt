package com.sorcerer.obelisk.qr

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import com.sorcerer.obelisk.R
import kotlin.math.min
import kotlin.math.sin

class ScanOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val colorGoldBright = ContextCompat.getColor(context, R.color.rune_gold_bright)
    private val colorArcaneBright = ContextCompat.getColor(context, R.color.rune_arcane_bright)
    private val colorSuccess = ContextCompat.getColor(context, R.color.rune_success)
    private val colorVeil = 0x990B0A12.toInt()

    private var scanProgress: Float = 0f
    private var pulseTime: Float = 0f
    private var lockProgress: Float = 0f
    private var locked: Boolean = false

    private val frameRect = RectF()
    private val cutoutPath = Path()
    private val bracketPath = Path()

    private val veilPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorVeil
        style = Paint.Style.FILL
    }
    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val subtleBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val beamLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }
    private val flashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private var scanAnimator: ValueAnimator? = null
    private var lockAnimator: ValueAnimator? = null

    private fun ensureScanAnimator() {
        if (scanAnimator != null) return
        scanAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2100L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                scanProgress = anim.animatedValue as Float
                pulseTime += 0.045f
                invalidate()
            }
            start()
        }
    }

    fun playLockOn(onComplete: () -> Unit) {
        if (locked) return
        locked = true
        scanAnimator?.cancel()
        lockAnimator?.cancel()
        lockAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 240L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                lockProgress = anim.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    onComplete()
                }
            })
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val size = min(w * 0.72f, 256f * density)
        val left = (w - size) * 0.5f
        val top = (h - size) * 0.5f
        frameRect.set(left, top, left + size, top + size)
        rebuildCutout(frameRect, 20f * density)
    }

    private fun rebuildCutout(rect: RectF, radius: Float) {
        cutoutPath.reset()
        cutoutPath.addRoundRect(rect, radius, radius, Path.Direction.CW)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!locked) ensureScanAnimator()
    }

    override fun onDetachedFromWindow() {
        scanAnimator?.cancel()
        scanAnimator = null
        lockAnimator?.cancel()
        lockAnimator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (frameRect.isEmpty) return

        // Dark veil with rounded cutout
        canvas.save()
        canvas.clipOutPath(cutoutPath)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), veilPaint)
        canvas.restore()

        val inset = if (locked) lockProgress * 12f * density else 0f
        val l = frameRect.left + inset
        val t = frameRect.top + inset
        val r = frameRect.right - inset
        val b = frameRect.bottom - inset
        val cornerLen = 36f * density
        val cornerR = 16f * density

        val pulse = 0.5f + 0.5f * sin(pulseTime * 2.2f)
        val activeColor = if (locked) {
            blendColors(colorGoldBright, colorSuccess, lockProgress)
        } else {
            colorGoldBright
        }

        // Subtle inner frame border
        subtleBorderPaint.color = withAlpha(
            if (locked) colorSuccess else colorArcaneBright,
            if (locked) 210 else 95
        )
        canvas.drawRoundRect(l, t, r, b, cornerR, cornerR, subtleBorderPaint)

        // Lock-on emerald flash
        if (locked) {
            val flashAlpha = ((1f - lockProgress * 0.45f) * 78f).toInt().coerceIn(0, 255)
            flashPaint.color = withAlpha(colorSuccess, flashAlpha)
            canvas.drawRoundRect(l, t, r, b, cornerR, cornerR, flashPaint)
        } else {
            // Sweeping golden-arcane scan beam clipped inside cutout
            canvas.save()
            canvas.clipPath(cutoutPath)
            val beamY = frameRect.top + 14f * density +
                    scanProgress * (frameRect.height() - 28f * density)
            val beamHeight = 32f * density
            beamPaint.shader = LinearGradient(
                0f, beamY - beamHeight, 0f, beamY + beamHeight,
                intArrayOf(
                    Color.TRANSPARENT,
                    withAlpha(colorArcaneBright, 70),
                    withAlpha(colorGoldBright, 120),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.45f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(frameRect.left, beamY - beamHeight, frameRect.right, beamY + beamHeight, beamPaint)
            beamLinePaint.color = withAlpha(colorGoldBright, 210)
            canvas.drawLine(frameRect.left + 12f * density, beamY, frameRect.right - 12f * density, beamY, beamLinePaint)
            canvas.restore()
        }

        // Pulsing corner brackets
        val bracketAlpha = if (locked) 255 else (185 + (pulse * 70f).toInt())
        bracketPaint.color = withAlpha(activeColor, bracketAlpha)
        bracketPath.reset()
        // Top-left
        bracketPath.moveTo(l, t + cornerLen)
        bracketPath.lineTo(l, t + cornerR)
        bracketPath.quadTo(l, t, l + cornerR, t)
        bracketPath.lineTo(l + cornerLen, t)
        // Top-right
        bracketPath.moveTo(r - cornerLen, t)
        bracketPath.lineTo(r - cornerR, t)
        bracketPath.quadTo(r, t, r, t + cornerR)
        bracketPath.lineTo(r, t + cornerLen)
        // Bottom-right
        bracketPath.moveTo(r, b - cornerLen)
        bracketPath.lineTo(r, b - cornerR)
        bracketPath.quadTo(r, b, r - cornerR, b)
        bracketPath.lineTo(r - cornerLen, b)
        // Bottom-left
        bracketPath.moveTo(l + cornerLen, b)
        bracketPath.lineTo(l + cornerR, b)
        bracketPath.quadTo(l, b, l, b - cornerR)
        bracketPath.lineTo(l, b - cornerLen)

        canvas.drawPath(bracketPath, bracketPaint)
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return (color and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)
    }

    private fun blendColors(c1: Int, c2: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        val r = (Color.red(c1) + (Color.red(c2) - Color.red(c1)) * f).toInt()
        val g = (Color.green(c1) + (Color.green(c2) - Color.green(c1)) * f).toInt()
        val b = (Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * f).toInt()
        return Color.argb(255, r, g, b)
    }
}
