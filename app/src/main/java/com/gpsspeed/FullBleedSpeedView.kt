package com.gpsspeed

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import androidx.annotation.ColorInt
import kotlin.math.min

/**
 * Lightweight custom view that measures exact glyph ink bounds (ignoring invisible font
 * ascent/descent padding) so speed digits fill edge-to-edge without layout passes.
 */
class FullBleedSpeedView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        fontFeatureSettings = "tnum"
        textAlign = Paint.Align.LEFT
    }

    private val refBounds = Rect()
    private val textBounds = Rect()

    private var speedText: String = "0"
    private var lastFittedLength: Int = -1
    private var lastFittedWidth: Int = -1
    private var lastFittedHeight: Int = -1

    fun setSpeedText(text: String) {
        if (speedText == text) return
        speedText = text
        if (text.length != lastFittedLength) {
            fitTextSize(width, height)
        }
        invalidate()
    }

    fun setSpeedColor(@ColorInt color: Int) {
        if (paint.color == color) return
        paint.color = color
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fitTextSize(w, h)
    }

    private fun fitTextSize(viewWidth: Int, viewHeight: Int) {
        val availW = (viewWidth - paddingLeft - paddingRight).toFloat()
        val availH = (viewHeight - paddingTop - paddingBottom).toFloat()
        if (availW <= 0f || availH <= 0f || speedText.isEmpty()) return

        val length = speedText.length
        if (length == lastFittedLength && viewWidth == lastFittedWidth && viewHeight == lastFittedHeight) {
            return
        }

        // Measure against "8" repeated so digits (e.g. "11" vs "88") keep rock-steady scale
        val reference = "8".repeat(length)
        val probeSize = 200f
        paint.textSize = probeSize
        paint.getTextBounds(reference, 0, reference.length, refBounds)

        val refW = refBounds.width().toFloat().coerceAtLeast(1f)
        val refH = refBounds.height().toFloat().coerceAtLeast(1f)

        val scaleW = (availW * WIDTH_FILL_RATIO) / refW
        val scaleH = (availH * HEIGHT_FILL_RATIO) / refH
        paint.textSize = probeSize * min(scaleW, scaleH)

        lastFittedLength = length
        lastFittedWidth = viewWidth
        lastFittedHeight = viewHeight
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (speedText.isEmpty() || width <= 0 || height <= 0) return

        if (lastFittedLength != speedText.length || lastFittedWidth != width || lastFittedHeight != height) {
            fitTextSize(width, height)
        }

        paint.getTextBounds(speedText, 0, speedText.length, textBounds)
        val contentCenterX = paddingLeft + (width - paddingLeft - paddingRight) / 2f
        val contentCenterY = paddingTop + (height - paddingTop - paddingBottom) / 2f

        val drawX = contentCenterX - textBounds.exactCenterX()
        val drawY = contentCenterY - textBounds.exactCenterY()
        canvas.drawText(speedText, drawX, drawY, paint)
    }

    companion object {
        private const val WIDTH_FILL_RATIO = 0.96f
        private const val HEIGHT_FILL_RATIO = 0.94f
    }
}
