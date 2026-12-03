package com.example.pocketscan.core.imaging

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.util.Log
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 身份证双面合版，对应扫描全能王的 TemplateInfo 身份证模板。
 *
 * A4（300dpi）页面，上下各放一张 85.6×54mm 的卡片，间距 20mm，水平居中。
 */
object IdCardComposer {

    private const val TAG = "PocketScanIdCard"

    private const val CARD_WIDTH_MM = 85.6f
    private const val CARD_HEIGHT_MM = 54f
    private const val GAP_MM = 20f
    private const val PAGE_WIDTH_MM = 210f
    private const val PAGE_HEIGHT_MM = 297f

    private const val DPI = 300f
    private const val MM_TO_PX = DPI / 25.4f
    private const val CARD_ASPECT = CARD_WIDTH_MM / CARD_HEIGHT_MM

    /** 把正面、反面合成到一张 A4 页面。 */
    fun compose(front: Bitmap, back: Bitmap): Bitmap {
        val pageWidth = (PAGE_WIDTH_MM * MM_TO_PX).roundToInt()
        val pageHeight = (PAGE_HEIGHT_MM * MM_TO_PX).roundToInt()
        val cardWidth = (CARD_WIDTH_MM * MM_TO_PX).roundToInt()
        val cardHeight = (CARD_HEIGHT_MM * MM_TO_PX).roundToInt()
        val gap = (GAP_MM * MM_TO_PX).roundToInt()
        val left = (pageWidth - cardWidth) / 2
        val top = (pageHeight - cardHeight * 2 - gap) / 2

        val frontCard = extractCard(front)
        val backCard = extractCard(back)
        try {
            val page = Bitmap.createBitmap(pageWidth, pageHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(page)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            drawCard(canvas, frontCard, left, top, cardWidth, cardHeight, paint)
            drawCard(canvas, backCard, left, top + cardHeight + gap, cardWidth, cardHeight, paint)
            return page
        } finally {
            frontCard.recycle()
            backCard.recycle()
        }
    }

    /**
     * 从照片中提取卡片：优先检测四角做透视矫正，失败时按 1.58 居中裁切兜底。
     */
    fun extractCard(source: Bitmap): Bitmap {
        val corners = runCatching { DocumentEdgeDetector.detect(source) }.getOrNull()
        if (corners != null && corners.size == 4 && isValidCardQuad(corners, source)) {
            return perspectiveToCard(source, corners)
        }
        Log.w(TAG, "未检测到卡片四角，使用居中裁切兜底")
        return centerCropCard(source)
    }

    private fun isValidCardQuad(corners: List<PointF>, source: Bitmap): Boolean {
        val topWidth = distance(corners[0], corners[1])
        val bottomWidth = distance(corners[3], corners[2])
        val leftHeight = distance(corners[0], corners[3])
        val rightHeight = distance(corners[1], corners[2])
        val averageWidth = (topWidth + bottomWidth) / 2f
        val averageHeight = (leftHeight + rightHeight) / 2f
        if (averageWidth <= 1f || averageHeight <= 1f) return false

        val ratio = averageWidth / averageHeight
        if (ratio < 1.25f || ratio > 2.0f) return false

        val area = absArea(corners)
        val frameArea = source.width.toDouble() * source.height.toDouble()
        return area in frameArea * 0.03..frameArea * 0.98
    }

    private fun perspectiveToCard(source: Bitmap, corners: List<PointF>): Bitmap {
        val width = (CARD_WIDTH_MM * MM_TO_PX).roundToInt()
        val height = (CARD_HEIGHT_MM * MM_TO_PX).roundToInt()
        val src = floatArrayOf(
            corners[0].x, corners[0].y,
            corners[1].x, corners[1].y,
            corners[2].x, corners[2].y,
            corners[3].x, corners[3].y
        )
        val dst = floatArrayOf(
            0f, 0f,
            width.toFloat(), 0f,
            width.toFloat(), height.toFloat(),
            0f, height.toFloat()
        )
        val matrix = Matrix().apply { setPolyToPoly(src, 0, dst, 0, 4) }
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(output).drawBitmap(
            source,
            matrix,
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        )
        return output
    }

    /** 按 1.58 比例居中裁切，宽度留 92% 余量，适配卡片大致占满取景框的场景。 */
    private fun centerCropCard(source: Bitmap): Bitmap {
        var cropWidth = source.width * 0.92f
        var cropHeight = cropWidth / CARD_ASPECT
        if (cropHeight > source.height * 0.92f) {
            cropHeight = source.height * 0.92f
            cropWidth = cropHeight * CARD_ASPECT
        }
        val left = (source.width - cropWidth) / 2f
        val top = (source.height - cropHeight) / 2f
        val width = (CARD_WIDTH_MM * MM_TO_PX).roundToInt()
        val height = (CARD_HEIGHT_MM * MM_TO_PX).roundToInt()
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(output).drawBitmap(
            source,
            android.graphics.Rect(
                left.roundToInt(),
                top.roundToInt(),
                (left + cropWidth).roundToInt(),
                (top + cropHeight).roundToInt()
            ),
            RectF(0f, 0f, width.toFloat(), height.toFloat()),
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        )
        return output
    }

    private fun drawCard(
        canvas: Canvas,
        card: Bitmap,
        left: Int,
        top: Int,
        slotWidth: Int,
        slotHeight: Int,
        paint: Paint
    ) {
        val scale = min(
            slotWidth.toFloat() / card.width,
            slotHeight.toFloat() / card.height
        )
        val drawWidth = card.width * scale
        val drawHeight = card.height * scale
        val dx = left + (slotWidth - drawWidth) / 2f
        val dy = top + (slotHeight - drawHeight) / 2f
        canvas.drawBitmap(
            card,
            null,
            RectF(dx, dy, dx + drawWidth, dy + drawHeight),
            paint
        )
    }

    private fun distance(a: PointF, b: PointF): Float = hypot(a.x - b.x, a.y - b.y)

    private fun absArea(points: List<PointF>): Double {
        var sum = 0.0
        for (i in points.indices) {
            val current = points[i]
            val next = points[(i + 1) % points.size]
            sum += current.x * next.y - next.x * current.y
        }
        return kotlin.math.abs(sum) / 2.0
    }
}
