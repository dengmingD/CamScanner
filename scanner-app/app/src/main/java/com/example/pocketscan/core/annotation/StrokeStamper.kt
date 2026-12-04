package com.example.pocketscan.core.annotation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.ui.geometry.Offset
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 把编辑器里的手写笔迹压到最终页面上。
 *
 * 笔迹坐标是编辑画布坐标；通过裁剪四角到输出矩形的透视变换映射到输出图。
 */
object StrokeStamper {

    private const val FILL_ALPHA = 110
    private const val LINE_HEIGHT = 1.2f

    enum class Shape {
        FREEHAND, LINE, ARROW, RECT, OVAL, TEXT, MOSAIC, MOSAIC_RECT, NOTE, STAMP
    }

    data class Stroke(
        val points: List<Offset>,
        val color: Int,
        val width: Float,
        val shape: Shape = Shape.FREEHAND,
        val text: String = "",
        val filled: Boolean = false,
        val mosaicScale: Float = 1f,
        val dashed: Boolean = false,
        val fontFamily: Int = 0,
        val noteColor: Int = 0,
        val pressures: List<Float> = emptyList()
    )

    fun stamp(
        page: Bitmap,
        strokes: List<Stroke>,
        cropQuad: List<Offset>,
        viewRect: RectF
    ): Bitmap {
        if (strokes.isEmpty() || cropQuad.size != 4 || viewRect.width() <= 0f) return page
        val output = page.copy(Bitmap.Config.ARGB_8888, true) ?: return page
        val canvas = Canvas(output)

        val src = floatArrayOf(
            cropQuad[0].x, cropQuad[0].y,
            cropQuad[1].x, cropQuad[1].y,
            cropQuad[2].x, cropQuad[2].y,
            cropQuad[3].x, cropQuad[3].y
        )
        val dst = floatArrayOf(
            0f, 0f,
            output.width.toFloat(), 0f,
            output.width.toFloat(), output.height.toFloat(),
            0f, output.height.toFloat()
        )
        val matrix = Matrix().apply {
            setPolyToPoly(src, 0, dst, 0, 4)
        }
        val widthScale = output.width / viewRect.width()

        for (stroke in strokes) {
            if (stroke.points.isEmpty() ||
                stroke.shape == Shape.MOSAIC ||
                stroke.shape == Shape.MOSAIC_RECT
            ) {
                continue
            }
            val mapped = FloatArray(stroke.points.size * 2)
            stroke.points.forEachIndexed { index, point ->
                mapped[index * 2] = point.x
                mapped[index * 2 + 1] = point.y
            }
            matrix.mapPoints(mapped)

            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = stroke.color
                style = Paint.Style.STROKE
                strokeWidth = (stroke.width * widthScale).coerceAtLeast(1f)
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                if (stroke.dashed) {
                    pathEffect = DashPathEffect(
                        floatArrayOf(strokeWidth * 2f, strokeWidth * 2f),
                        0f
                    )
                }
            }
            when (stroke.shape) {
                Shape.FREEHAND -> {
                    val baseWidth = paint.strokeWidth
                    val pressures = stroke.pressures
                    val variable = pressures.size == stroke.points.size &&
                        pressures.distinct().size > 1
                    if (variable) {
                        for (i in 1 until stroke.points.size) {
                            val pressure = ((pressures[i - 1] + pressures[i]) / 2f)
                                .coerceIn(0.3f, 1.8f)
                            paint.strokeWidth = (baseWidth * pressure)
                                .coerceAtLeast(1f)
                            canvas.drawLine(
                                mapped[(i - 1) * 2],
                                mapped[(i - 1) * 2 + 1],
                                mapped[i * 2],
                                mapped[i * 2 + 1],
                                paint
                            )
                        }
                        paint.strokeWidth = baseWidth
                    } else {
                        val path = Path()
                        path.moveTo(mapped[0], mapped[1])
                        if (stroke.points.size == 2) {
                            path.lineTo(mapped[2], mapped[3])
                        } else {
                            // 与预览一致：二次贝塞尔经过相邻点中点做平滑
                            for (i in 1 until stroke.points.size - 1) {
                                val px = mapped[i * 2]
                                val py = mapped[i * 2 + 1]
                                val nx = mapped[(i + 1) * 2]
                                val ny = mapped[(i + 1) * 2 + 1]
                                path.quadTo(px, py, (px + nx) / 2f, (py + ny) / 2f)
                            }
                            val lastIndex = (stroke.points.size - 1) * 2
                            path.lineTo(mapped[lastIndex], mapped[lastIndex + 1])
                        }
                        canvas.drawPath(path, paint)
                    }
                }
                Shape.LINE, Shape.ARROW -> {
                    val endIndex = stroke.points.size - 1
                    val x1 = mapped[0]
                    val y1 = mapped[1]
                    val x2 = mapped[endIndex * 2]
                    val y2 = mapped[endIndex * 2 + 1]
                    canvas.drawLine(x1, y1, x2, y2, paint)
                    if (stroke.shape == Shape.ARROW) {
                        val angle = atan2(y2 - y1, x2 - x1)
                        val head = (paint.strokeWidth * 4f).coerceAtLeast(12f)
                        val spread = 0.5f
                        canvas.drawLine(
                            x2,
                            y2,
                            x2 - head * cos(angle - spread),
                            y2 - head * sin(angle - spread),
                            paint
                        )
                        canvas.drawLine(
                            x2,
                            y2,
                            x2 - head * cos(angle + spread),
                            y2 - head * sin(angle + spread),
                            paint
                        )
                    }
                }
                Shape.RECT -> {
                    val endIndex = stroke.points.size - 1
                    val left = minOf(mapped[0], mapped[endIndex * 2])
                    val top = minOf(mapped[1], mapped[endIndex * 2 + 1])
                    val right = maxOf(mapped[0], mapped[endIndex * 2])
                    val bottom = maxOf(mapped[1], mapped[endIndex * 2 + 1])
                    if (stroke.filled) {
                        paint.style = Paint.Style.FILL
                        paint.alpha = FILL_ALPHA
                    }
                    canvas.drawRect(left, top, right, bottom, paint)
                }
                Shape.OVAL -> {
                    val endIndex = stroke.points.size - 1
                    val left = minOf(mapped[0], mapped[endIndex * 2])
                    val top = minOf(mapped[1], mapped[endIndex * 2 + 1])
                    val right = maxOf(mapped[0], mapped[endIndex * 2])
                    val bottom = maxOf(mapped[1], mapped[endIndex * 2 + 1])
                    if (stroke.filled) {
                        paint.style = Paint.Style.FILL
                        paint.alpha = FILL_ALPHA
                    }
                    canvas.drawOval(left, top, right, bottom, paint)
                }
                Shape.TEXT -> {
                    paint.style = Paint.Style.FILL
                    paint.textSize = (stroke.width * widthScale).coerceAtLeast(8f)
                    paint.typeface = when (stroke.fontFamily) {
                        1 -> Typeface.SERIF
                        2 -> Typeface.MONOSPACE
                        else -> Typeface.DEFAULT
                    }
                    val lines = stroke.text.split('\n')
                    val lineHeight = paint.textSize * LINE_HEIGHT
                    lines.forEachIndexed { index, line ->
                        canvas.drawText(
                            line,
                            mapped[0],
                            mapped[1] + paint.textSize + lineHeight * index,
                            paint
                        )
                    }
                }
                Shape.NOTE -> {
                    val textSize = (stroke.width * widthScale).coerceAtLeast(8f)
                    paint.style = Paint.Style.FILL
                    paint.textSize = textSize
                    paint.typeface = when (stroke.fontFamily) {
                        1 -> Typeface.SERIF
                        2 -> Typeface.MONOSPACE
                        else -> Typeface.DEFAULT
                    }
                    val lines = stroke.text.split('\n')
                    val lineHeight = textSize * LINE_HEIGHT
                    val textWidth = lines.maxOf { paint.measureText(it) }
                    val pad = textSize * 0.45f
                    val left = mapped[0]
                    val top = mapped[1]
                    val rect = RectF(
                        left,
                        top,
                        left + textWidth + pad * 2,
                        top + textSize + lineHeight * (lines.size - 1) + pad * 2
                    )
                    paint.color = if (stroke.noteColor != 0) {
                        stroke.noteColor
                    } else {
                        0xFFFFF59D.toInt()
                    }
                    paint.alpha = 235
                    canvas.drawRoundRect(rect, pad, pad, paint)
                    paint.color = stroke.color
                    paint.alpha = 255
                    lines.forEachIndexed { index, line ->
                        canvas.drawText(
                            line,
                            left + pad,
                            top + pad + textSize + lineHeight * index,
                            paint
                        )
                    }
                }
                Shape.STAMP -> {
                    val textSize = (stroke.width * widthScale).coerceAtLeast(8f)
                    val radius = textSize * 0.9f
                    val cx = mapped[0]
                    val cy = mapped[1]
                    paint.style = Paint.Style.FILL
                    paint.color = 0xFFFFFFFF.toInt()
                    canvas.drawCircle(cx, cy, radius * 1.1f, paint)
                    paint.color = stroke.color
                    canvas.drawCircle(cx, cy, radius, paint)
                    paint.color = 0xFFFFFFFF.toInt()
                    paint.textSize = textSize
                    paint.typeface = Typeface.DEFAULT_BOLD
                    paint.textAlign = Paint.Align.CENTER
                    val fm = paint.fontMetrics
                    canvas.drawText(
                        stroke.text,
                        cx,
                        cy - (fm.ascent + fm.descent) / 2f,
                        paint
                    )
                    paint.textAlign = Paint.Align.LEFT
                }
                Shape.MOSAIC -> Unit
                Shape.MOSAIC_RECT -> Unit
            }
            paint.reset()
        }
        return output
    }

    /**
     * 马赛克笔迹：先把笔迹路径画成蒙版，再按块取平均色回填蒙版覆盖的像素。
     * 坐标与 [stamp] 相同，用裁剪四角到输出矩形的透视矩阵映射。
     */
    fun applyMosaic(
        page: Bitmap,
        strokes: List<Stroke>,
        cropQuad: List<Offset>,
        viewRect: RectF
    ): Bitmap {
        val mosaicStrokes = strokes.filter {
            (it.shape == Shape.MOSAIC || it.shape == Shape.MOSAIC_RECT) && it.points.isNotEmpty()
        }
        if (mosaicStrokes.isEmpty() || cropQuad.size != 4 || viewRect.width() <= 0f) return page
        val output = page.copy(Bitmap.Config.ARGB_8888, true) ?: return page

        val src = floatArrayOf(
            cropQuad[0].x, cropQuad[0].y,
            cropQuad[1].x, cropQuad[1].y,
            cropQuad[2].x, cropQuad[2].y,
            cropQuad[3].x, cropQuad[3].y
        )
        val dst = floatArrayOf(
            0f, 0f,
            output.width.toFloat(), 0f,
            output.width.toFloat(), output.height.toFloat(),
            0f, output.height.toFloat()
        )
        val matrix = Matrix().apply {
            setPolyToPoly(src, 0, dst, 0, 4)
        }
        val widthScale = output.width / viewRect.width()

        val mask = Bitmap.createBitmap(output.width, output.height, Bitmap.Config.ARGB_8888)
        val maskCanvas = Canvas(mask)
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            style = Paint.Style.FILL
        }
        var maxBlock = 0f
        for (stroke in mosaicStrokes) {
            val mapped = FloatArray(stroke.points.size * 2)
            stroke.points.forEachIndexed { index, point ->
                mapped[index * 2] = point.x
                mapped[index * 2 + 1] = point.y
            }
            matrix.mapPoints(mapped)
            if (stroke.shape == Shape.MOSAIC_RECT) {
                val left = minOf(mapped[0], mapped[mapped.size - 2])
                val top = minOf(mapped[1], mapped[mapped.size - 1])
                val right = maxOf(mapped[0], mapped[mapped.size - 2])
                val bottom = maxOf(mapped[1], mapped[mapped.size - 1])
                strokePaint.style = Paint.Style.FILL
                maskCanvas.drawRect(left, top, right, bottom, strokePaint)
                strokePaint.style = Paint.Style.STROKE
                maxBlock = maxOf(
                    maxBlock,
                    minOf(right - left, bottom - top) * 0.06f * stroke.mosaicScale
                )
            } else {
                val strokeWidth = (stroke.width * widthScale).coerceAtLeast(2f)
                maxBlock = maxOf(
                    maxBlock,
                    strokeWidth * 0.7f * stroke.mosaicScale
                )
                if (stroke.points.size == 1) {
                    maskCanvas.drawCircle(mapped[0], mapped[1], strokeWidth / 2f, dotPaint)
                } else {
                    val path = Path()
                    path.moveTo(mapped[0], mapped[1])
                    for (i in 1 until stroke.points.size) {
                        path.lineTo(mapped[i * 2], mapped[i * 2 + 1])
                    }
                    strokePaint.strokeWidth = strokeWidth
                    maskCanvas.drawPath(path, strokePaint)
                }
            }
        }
        val block = maxBlock.roundToInt().coerceIn(10, 64)
        pixelateMasked(output, mask, block)
        mask.recycle()
        return output
    }

    /** 按 block 分块，只对蒙版覆盖到的像素替换为所在块的平均色。 */
    private fun pixelateMasked(output: Bitmap, mask: Bitmap, block: Int) {
        val width = output.width
        val height = output.height
        val colors = IntArray(block * block)
        val maskColors = IntArray(block * block)
        var top = 0
        while (top < height) {
            val rows = minOf(block, height - top)
            var left = 0
            while (left < width) {
                val cols = minOf(block, width - left)
                val count = cols * rows
                mask.getPixels(maskColors, 0, cols, left, top, cols, rows)
                var covered = false
                for (i in 0 until count) {
                    if ((maskColors[i] ushr 24) != 0) {
                        covered = true
                        break
                    }
                }
                if (covered) {
                    output.getPixels(colors, 0, cols, left, top, cols, rows)
                    var a = 0L
                    var r = 0L
                    var g = 0L
                    var b = 0L
                    for (i in 0 until count) {
                        val pixel = colors[i]
                        a += (pixel ushr 24) and 0xFF
                        r += (pixel shr 16) and 0xFF
                        g += (pixel shr 8) and 0xFF
                        b += pixel and 0xFF
                    }
                    val average = ((a / count).toInt() shl 24) or
                        ((r / count).toInt() shl 16) or
                        ((g / count).toInt() shl 8) or
                        (b / count).toInt()
                    for (i in 0 until count) {
                        if ((maskColors[i] ushr 24) != 0) colors[i] = average
                    }
                    output.setPixels(colors, 0, cols, left, top, cols, rows)
                }
                left += block
            }
            top += block
        }
    }
}
