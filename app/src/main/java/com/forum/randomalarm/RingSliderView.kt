package com.forum.randomalarm

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/**
 * Single-mode ring control: a horizontal track with the knob in the middle.
 * Slide right past the end -> snooze. Slide left past the end -> dismiss.
 * Otherwise the knob springs back to the middle. No other dismiss method.
 *
 * v1.2 look: taller track with a teal vertical gradient, the two ends
 * labelled 关闭 / 贪睡, and a white knob with a teal border and a music
 * note, so it reads as "slide the note to wake or snooze".
 */
class RingSliderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    interface Listener {
        fun onSnooze()
        fun onDismiss()
    }

    var listener: Listener? = null

    private var knobX = 0f
    private var dragging = false
    private var fired = false
    private var animator: ValueAnimator? = null
    private var trackGradient: LinearGradient? = null

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
        setShadowLayer(10f, 0f, 5f, Color.argb(110, 0, 0, 0))
    }
    private val knobBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#004957")
        style = Paint.Style.STROKE
        strokeWidth = 7f
    }
    private val notePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#004957")
        textAlign = Paint.Align.CENTER
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 44f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val zonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    init {
        // Shadow needs a software layer to draw reliably.
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        knobX = w / 2f
        val trackH = h * 0.62f
        val top = (h - trackH) / 2f
        trackGradient = LinearGradient(
            0f, top, 0f, top + trackH,
            Color.parseColor("#2E8B9A"),
            Color.parseColor("#004957"),
            Shader.TileMode.CLAMP
        )
    }

    fun reset() {
        animator?.cancel()
        fired = false
        knobX = width / 2f
        invalidate()
    }

    private fun knobRadius(): Float = height * 0.44f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val trackH = h * 0.62f
        val top = (h - trackH) / 2f
        val rect = RectF(0f, top, w, top + trackH)
        // end zones tint as the knob approaches them
        val frac = (knobX - w / 2f) / (w / 2f) // -1 .. 1
        if (frac < 0) {
            zonePaint.color = Color.argb((-frac * 130).toInt(), 192, 57, 43)
            canvas.drawRoundRect(
                RectF(0f, top, w / 2f, top + trackH), trackH / 2, trackH / 2, zonePaint
            )
        } else if (frac > 0) {
            zonePaint.color = Color.argb((frac * 130).toInt(), 30, 125, 79)
            canvas.drawRoundRect(
                RectF(w / 2f, top, w, top + trackH), trackH / 2, trackH / 2, zonePaint
            )
        }
        trackPaint.shader = trackGradient
        canvas.drawRoundRect(rect, trackH / 2, trackH / 2, trackPaint)
        // end labels
        val y = h / 2f - (labelPaint.descent() + labelPaint.ascent()) / 2f
        canvas.drawText("关闭", w * 0.15f, y, labelPaint)
        canvas.drawText("贪睡", w * 0.85f, y, labelPaint)
        // knob: white circle, teal ring, music note
        val r = knobRadius()
        canvas.drawCircle(knobX, h / 2f, r, knobPaint)
        canvas.drawCircle(knobX, h / 2f, r - 3f, knobBorderPaint)
        notePaint.textSize = r * 1.15f
        val noteY = h / 2f - (notePaint.descent() + notePaint.ascent()) / 2f
        canvas.drawText("♪", knobX, noteY, notePaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                if (abs(event.x - knobX) <= knobRadius() * 2.2f || !dragging) {
                    dragging = true
                    animator?.cancel()
                    knobX = event.x.coerceIn(knobRadius(), width - knobRadius())
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging) {
                    knobX = event.x.coerceIn(knobRadius(), width - knobRadius())
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    dragging = false
                    val w = width.toFloat()
                    if (!fired && knobX >= w * 0.82f) {
                        fired = true
                        listener?.onSnooze()
                    } else if (!fired && knobX <= w * 0.18f) {
                        fired = true
                        listener?.onDismiss()
                    } else {
                        animateBack()
                    }
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    private fun animateBack() {
        val start = knobX
        val end = width / 2f
        animator?.cancel()
        animator = ValueAnimator.ofFloat(start, end).apply {
            duration = 200
            addUpdateListener {
                knobX = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }
}
