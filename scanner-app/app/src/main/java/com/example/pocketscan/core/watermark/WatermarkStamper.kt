package com.example.pocketscan.core.watermark

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import kotlin.math.hypot
import kotlin.math.max

/** 把文字水印合成到页面位图，返回新位图（输入不被修改）。 */
object WatermarkStamper {

    private const val MARGIN_RATIO = 0.04f
    private const val TILED_ROTATION_DEGREES = -30f

    fun stamp(page: Bitmap, config: WatermarkConfig): Bitmap {
        val text = config.text.trim()
        if (text.isEmpty() || config.alpha <= 0f) return page
        val output = page.copy(Bitmap.Config.ARGB_8888, true) ?: return page
        val canvas = Canvas(output)
        val textSize = max(8f, page.width * config.textSizeRatio.coerceIn(0.015f, 0.2f))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = config.color
            alpha = (config.alpha.coerceIn(0.05f, 1f) * 255).toInt()
            this.textSize = textSize
            typeface = Typeface.DEFAULT
        }
        if (config.tiled) {
            drawTiled(canvas, paint, text, page.width, page.height)
        } else {
            drawSingle(canvas, paint, text, page.width, page.height, config.position)
        }
        return output
    }

    private fun drawSingle(
        canvas: Canvas,
        paint: Paint,
        text: String,
        width: Int,
        height: Int,
        position: WatermarkPosition
    ) {
        val textWidth = paint.measureText(text)
        val metrics = paint.fontMetrics
        val margin = width * MARGIN_RATIO

        val x = when (position) {
            WatermarkPosition.TOP_LEFT, WatermarkPosition.CENTER_LEFT, WatermarkPosition.BOTTOM_LEFT ->
                margin
            WatermarkPosition.TOP_CENTER, WatermarkPosition.CENTER, WatermarkPosition.BOTTOM_CENTER ->
                (width - textWidth) / 2f
            WatermarkPosition.TOP_RIGHT, WatermarkPosition.CENTER_RIGHT, WatermarkPosition.BOTTOM_RIGHT ->
                width - margin - textWidth
        }
        val y = when (position) {
            WatermarkPosition.TOP_LEFT, WatermarkPosition.TOP_CENTER, WatermarkPosition.TOP_RIGHT ->
                margin - metrics.ascent
            WatermarkPosition.CENTER_LEFT, WatermarkPosition.CENTER, WatermarkPosition.CENTER_RIGHT ->
                height / 2f - (metrics.ascent + metrics.descent) / 2f
            WatermarkPosition.BOTTOM_LEFT, WatermarkPosition.BOTTOM_CENTER, WatermarkPosition.BOTTOM_RIGHT ->
                height - margin - metrics.descent
        }
        canvas.drawText(text, x, y, paint)
    }

    private fun drawTiled(canvas: Canvas, paint: Paint, text: String, width: Int, height: Int) {
        val textWidth = paint.measureText(text)
        val stepX = textWidth + paint.textSize * 3f
        val stepY = paint.textSize * 5f
        val centerX = width / 2f
        val centerY = height / 2f
        val radius = hypot(width.toFloat(), height.toFloat()) / 2f + stepX

        canvas.save()
        canvas.rotate(TILED_ROTATION_DEGREES, centerX, centerY)
        var row = 0
        var y = centerY - radius
        while (y <= centerY + radius) {
            val stagger = if (row % 2 == 0) 0f else stepX / 2f
            var x = centerX - radius - stagger
            while (x <= centerX + radius) {
                canvas.drawText(text, x, y, paint)
                x += stepX
            }
            y += stepY
            row++
        }
        canvas.restore()
    }
}
