package dev.caraalink.video

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * Three little bars that bounce while the radio plays and rest low when it doesn't. Redraws about seven
 * times a second only while playing and on screen, so the car's video stream stays light otherwise.
 */
class CarEqualizer(context: Context, color: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private val rect = RectF()
    private var phase = 0
    private var attached = false

    var playing = false
        set(value) {
            if (field == value) return
            field = value
            removeCallbacks(tick)
            if (value && attached) postDelayed(tick, FRAME_MS)
            invalidate()
        }

    private val tick = object : Runnable {
        override fun run() {
            phase++
            invalidate()
            if (playing && attached) postDelayed(this, FRAME_MS)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        if (playing) postDelayed(tick, FRAME_MS)
    }

    override fun onDetachedFromWindow() {
        attached = false
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val gap = w * 0.18f
        val barW = (w - gap * 2) / 3
        for (i in 0 until 3) {
            val level = if (playing) LEVELS[(phase + i * 3) % LEVELS.size] else 0.3f
            val top = h * (1f - level)
            val left = i * (barW + gap)
            rect.set(left, top, left + barW, h)
            canvas.drawRoundRect(rect, barW / 2, barW / 2, paint)
        }
    }

    companion object {
        private const val FRAME_MS = 140L
        private val LEVELS = floatArrayOf(0.35f, 0.8f, 0.55f, 1f, 0.45f, 0.7f, 0.3f, 0.9f, 0.6f)
    }
}
