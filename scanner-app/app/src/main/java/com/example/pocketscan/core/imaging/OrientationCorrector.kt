package com.example.pocketscan.core.imaging

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Log
import com.example.pocketscan.core.ocr.OcrEngine
import com.example.pocketscan.core.ocr.OcrLine

/**
 * 基于 OCR 的文档方向纠正，对应扫描全能王的 getDocDirection（0/90/180/270）。
 *
 * 没有方向模型时，用现有 PP-OCRv6 对四个方向各识别一次，
 * 按"有效字符数 × 置信度"打分，取最高分的方向。
 */
object OrientationCorrector {

    private const val TAG = "PocketScanRotate"

    private val CANDIDATES = intArrayOf(0, 90, 180, 270)

    /** 低于该分数认为页面没有足够文字，不做旋转。 */
    private const val MIN_SCORE = 2.0

    /** 单行置信度低于该值不计分。 */
    private const val MIN_LINE_CONFIDENCE = 0.3f

    /** 返回让页面转正所需的顺时针角度（0/90/180/270）。 */
    fun detectRotation(context: Context, source: Bitmap): Int {
        if (!DocumentEdgeDetector.isAvailable()) {
            Log.w(TAG, "OpenCV 不可用，跳过方向检测")
            return 0
        }
        var bestRotation = 0
        var bestScore = 0.0
        for (degrees in CANDIDATES) {
            val candidate = if (degrees == 0) source else rotate(source, degrees)
            try {
                val lines = OcrEngine.recognize(context, candidate)
                val score = score(lines)
                if (score > bestScore) {
                    bestScore = score
                    bestRotation = degrees
                }
            } catch (error: Exception) {
                Log.w(TAG, "方向 $degrees 识别失败: ${error.message}")
            } finally {
                if (candidate !== source) candidate.recycle()
            }
        }
        if (bestScore < MIN_SCORE) {
            Log.i(TAG, "文字不足，保持原方向，bestScore=$bestScore")
            return 0
        }
        Log.i(TAG, "方向检测完成: rotation=$bestRotation, score=$bestScore")
        return bestRotation
    }

    /** 顺时针旋转，返回新 Bitmap。 */
    fun rotate(source: Bitmap, degrees: Int): Bitmap {
        if (degrees % 360 == 0) return source
        val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    private fun score(lines: List<OcrLine>): Double = lines.sumOf { line ->
        if (line.confidence < MIN_LINE_CONFIDENCE) {
            0.0
        } else {
            line.text.count { !it.isWhitespace() } * line.confidence.toDouble()
        }
    }
}
