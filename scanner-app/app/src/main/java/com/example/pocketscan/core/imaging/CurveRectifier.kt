package com.example.pocketscan.core.imaging

import android.graphics.Bitmap
import android.util.Log
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 书页弯曲拉直。
 *
 * 对应扫描全能王 native 侧 `CropDewarpImagePos_new` 的简化版：那边用 MNN 模型
 * 预测位移场，这里用几何方法——逐行找出页面左右边缘，再把每条扫描线按
 * 边缘区间归一化到整幅宽度，从而把弧形的左右边界拉直。
 *
 * 成立前提：页面主要沿纵向弯曲（书脊侧外凸），上下边缘近似水平。
 * 这是书页拍照最常见的变形形态。
 *
 * 安全策略：边缘检测不可靠时（有效行太少、弯曲幅度异常）原图返回，不做任何修改。
 */
object CurveRectifier {

    private const val TAG = "PocketScanCurve"

    /** 边界检测的分析尺寸，长边压到这个值。 */
    private const val ANALYSIS_SIDE = 900.0

    /** 单侧边缘的弯曲幅度超过画面宽度的这个比例，视为检测噪声。 */
    private const val MAX_BEND_RATIO = 0.25

    /** 平滑后相邻行的边缘跳变上限（像素），超过说明检测不稳。 */
    private const val SMOOTH_JUMP_LIMIT = 6f

    /** 边缘序列的平滑半径（行）。 */
    private const val SMOOTH_RADIUS = 7

    /** 有效行占比低于此值，放弃矫正。 */
    private const val MIN_VALID_ROW_RATIO = 0.6

    /** 偏离中位数的容差，占画面宽度比例，用于剔除阴影造成的离群行。 */
    private const val OUTLIER_TOLERANCE = 0.15f

    /** 白纸判定：饱和度上限、亮度下限，与 DocumentEdgeDetector 保持一致。 */
    private const val PAPER_MAX_SATURATION = 60.0
    private const val PAPER_MIN_VALUE = 140.0

    fun rectify(source: Bitmap): Bitmap {
        if (!DocumentEdgeDetector.isAvailable()) return source
        return runCatching { doRectify(source) }.getOrElse { error ->
            Log.w(TAG, "曲线矫正失败: ${error.message}")
            source
        }
    }

    private fun doRectify(source: Bitmap): Bitmap {
        if (source.width < 64 || source.height < 64) return source

        val scale = min(1.0, ANALYSIS_SIDE / max(source.width, source.height).toDouble())
        val analysisWidth = (source.width * scale).toInt().coerceAtLeast(16)
        val analysisHeight = (source.height * scale).toInt().coerceAtLeast(16)
        val small = if (scale < 1.0) {
            Bitmap.createScaledBitmap(source, analysisWidth, analysisHeight, true)
        } else {
            source
        }

        val rgba = Mat()
        val rgb = Mat()
        val hsv = Mat()
        val mask = Mat()
        val mapX = Mat()
        val mapY = Mat()
        val src = Mat()
        val dst = Mat()
        try {
            Utils.bitmapToMat(small, rgba)
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV)
            Core.inRange(
                hsv,
                Scalar(0.0, 0.0, PAPER_MIN_VALUE),
                Scalar(180.0, PAPER_MAX_SATURATION, 255.0),
                mask
            )
            // 先去掉孤立噪点，再用闭运算填掉表格、阴影造成的内部空洞，
            // 否则逐行扫描会被纸张内部的暗区带偏
            val denoiseKernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))
            val fillKernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(21.0, 21.0))
            try {
                Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_OPEN, denoiseKernel)
                Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_CLOSE, fillKernel)
            } finally {
                denoiseKernel.release()
                fillKernel.release()
            }

            val width = mask.cols()
            val height = mask.rows()
            val bytes = ByteArray(width * height)
            mask.get(0, 0, bytes)

            val left = FloatArray(height) { Float.NaN }
            val right = FloatArray(height) { Float.NaN }
            var validRows = 0
            for (y in 0 until height) {
                val base = y * width
                var l = -1
                var r = -1
                for (x in 0 until width) {
                    if (bytes[base + x].toInt() != 0) {
                        l = x
                        break
                    }
                }
                for (x in width - 1 downTo 0) {
                    if (bytes[base + x].toInt() != 0) {
                        r = x
                        break
                    }
                }
                // 跨度太小的行通常是画面顶/底的边界行，不是有效纸面，跳过
                if (l >= 0 && r > l && (r - l) > width * 0.5) {
                    left[y] = l.toFloat()
                    right[y] = r.toFloat()
                    validRows++
                }
            }
            if (validRows < height * MIN_VALID_ROW_RATIO) {
                Log.d(TAG, "有效行不足($validRows/$height)，跳过曲线矫正")
                return source
            }

            // 剔除偏离中位数的行：纸张边缘的阴影、反光会让个别行边界骤然内缩
            rejectOutliers(left, width * OUTLIER_TOLERANCE)
            rejectOutliers(right, width * OUTLIER_TOLERANCE)
            validRows = left.count { !it.isNaN() }
            if (validRows < height * MIN_VALID_ROW_RATIO) {
                Log.d(TAG, "剔除离群后有效行不足($validRows/$height)，跳过曲线矫正")
                return source
            }

            fillGaps(left)
            fillGaps(right)
            val smoothLeft = smooth(left)
            val smoothRight = smooth(right)

            // 弯曲幅度过大通常是检测把背景当成了纸张，直接放弃
            val leftBend = bendRatio(smoothLeft, width)
            val rightBend = bendRatio(smoothRight, width)
            if (leftBend > MAX_BEND_RATIO || rightBend > MAX_BEND_RATIO) {
                Log.d(
                    TAG,
                    "边缘弯曲异常，跳过曲线矫正 valid=$validRows/$height " +
                        "L=$leftBend R=$rightBend " +
                        "left=${smoothLeft.minOrNull()}~${smoothLeft.maxOrNull()} " +
                        "right=${smoothRight.minOrNull()}~${smoothRight.maxOrNull()}"
                )
                return source
            }
            // 平滑后仍有大跳变，说明边缘检测不稳，拉伸会出波浪
            if (!isSmooth(smoothLeft) || !isSmooth(smoothRight)) {
                Log.d(TAG, "边缘曲线不平滑，跳过曲线矫正")
                return source
            }

            val targetWidth = source.width
            val targetHeight = source.height
            val inverse = 1.0 / scale

            val mapXData = FloatArray(width * height)
            val mapYData = FloatArray(width * height)
            for (y in 0 until height) {
                val l = smoothLeft[y]
                val r = smoothRight[y]
                val span = r - l
                val rowBase = y * width
                for (x in 0 until width) {
                    val ratio = if (width > 1) x.toFloat() / (width - 1) else 0f
                    mapXData[rowBase + x] = (l + ratio * span) * inverse.toFloat()
                    mapYData[rowBase + x] = y * inverse.toFloat()
                }
            }

            mapX.create(height, width, CvType.CV_32F)
            mapY.create(height, width, CvType.CV_32F)
            mapX.put(0, 0, mapXData)
            mapY.put(0, 0, mapYData)

            Imgproc.resize(
                mapX,
                mapX,
                Size(targetWidth.toDouble(), targetHeight.toDouble()),
                0.0,
                0.0,
                Imgproc.INTER_LINEAR
            )
            Imgproc.resize(
                mapY,
                mapY,
                Size(targetWidth.toDouble(), targetHeight.toDouble()),
                0.0,
                0.0,
                Imgproc.INTER_LINEAR
            )

            Utils.bitmapToMat(source, src)
            Imgproc.remap(src, dst, mapX, mapY, Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE)
            val output = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(dst, output)
            Log.d(TAG, "曲线矫正完成 有效行=$validRows/$height")
            if (source !== small) small.recycle()
            return output
        } finally {
            rgba.release()
            rgb.release()
            hsv.release()
            mask.release()
            mapX.release()
            mapY.release()
            src.release()
            dst.release()
            if (small !== source && !small.isRecycled) small.recycle()
        }
    }

    /** 剔除偏离中位数的行，设为 NaN 交给后续填补。 */
    private fun rejectOutliers(values: FloatArray, tolerance: Float) {
        val sorted = values.filter { !it.isNaN() }.sorted()
        if (sorted.isEmpty()) return
        val median = sorted[sorted.size / 2]
        for (i in values.indices) {
            if (!values[i].isNaN() && abs(values[i] - median) > tolerance) {
                values[i] = Float.NaN
            }
        }
    }

    /** 用最近的有效值填补 NaN 空洞。 */
    private fun fillGaps(values: FloatArray) {
        var lastValid = Float.NaN
        for (i in values.indices) {
            if (values[i].isNaN()) {
                if (!lastValid.isNaN()) values[i] = lastValid
            } else {
                lastValid = values[i]
            }
        }
        var nextValid = Float.NaN
        for (i in values.indices.reversed()) {
            if (values[i].isNaN()) {
                if (!nextValid.isNaN()) values[i] = nextValid
            } else {
                nextValid = values[i]
            }
        }
    }

    /** 均值平滑，抑制逐行抖动。 */
    private fun smooth(values: FloatArray): FloatArray {
        val out = FloatArray(values.size)
        for (i in values.indices) {
            var sum = 0.0
            var count = 0
            val from = max(0, i - SMOOTH_RADIUS)
            val to = min(values.size - 1, i + SMOOTH_RADIUS)
            for (j in from..to) {
                if (!values[j].isNaN()) {
                    sum += values[j]
                    count++
                }
            }
            out[i] = if (count > 0) (sum / count).toFloat() else 0f
        }
        return out
    }

    /** 平滑后的曲线相邻行跳变都在限值内，才认为检测可信。 */
    private fun isSmooth(values: FloatArray): Boolean {
        for (i in 1 until values.size) {
            if (abs(values[i] - values[i - 1]) > SMOOTH_JUMP_LIMIT) return false
        }
        return true
    }

    private fun bendRatio(values: FloatArray, width: Int): Double {        var minValue = Float.MAX_VALUE
        var maxValue = -Float.MAX_VALUE
        values.forEach {
            if (!it.isNaN()) {
                if (it < minValue) minValue = it
                if (it > maxValue) maxValue = it
            }
        }
        if (minValue > maxValue || width <= 0) return 0.0
        return (maxValue - minValue).toDouble() / width
    }
}
