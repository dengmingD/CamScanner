package com.example.pocketscan.core.imaging

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.Log
import org.opencv.android.Utils
import org.opencv.calib3d.Calib3d
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDMatch
import org.opencv.core.MatOfKeyPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.features2d.BFMatcher
import org.opencv.features2d.DescriptorMatcher
import org.opencv.features2d.ORB
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 简易长图拼接：对应扫描全能王 LargeScan 的"连续录制 + 关键帧拼接"。
 *
 * 与 native 的 ImageStitchSilverBullet 相比做了大幅简化：
 * - 只估计相邻两帧的平移（校验旋转/缩放），不做 APAP 局部形变；
 * - 有重叠时按纵向渐变融合，没有重叠时直接纵向拼接；
 * - 只支持纵向长图，横向拍摄会走纵向拼接兜底。
 */
object LongImageStitcher {

    private const val TAG = "PocketScanStitch"

    /** 特征匹配前把图压到长边该尺寸。 */
    private const val MATCH_WORK_SIDE = 900.0

    /** knn 匹配的 ratio test 阈值。 */
    private const val RATIO = 0.75f

    /** 少于该匹配数视为两帧无重叠。 */
    private const val MIN_MATCHES = 15

    /** 只接受小角度旋转，否则认为不是同一段文档。 */
    private const val MAX_ANGLE = 4.0

    /** 输出长图的最大宽度。 */
    private const val TARGET_MAX_WIDTH = 1200

    /** 画布像素上限，超出直接退回纵向拼接，避免 OOM。 */
    private const val MAX_CANVAS_PIXELS = 6_000_000.0

    fun stitch(sources: List<Bitmap>): Bitmap {
        require(sources.isNotEmpty()) { "没有可拼接的图片" }
        if (sources.size == 1) {
            return sources[0].copy(Bitmap.Config.ARGB_8888, false)
        }
        if (!DocumentEdgeDetector.isAvailable()) {
            Log.w(TAG, "OpenCV 不可用，回退纵向拼接")
            return verticalConcat(sources)
        }
        return runCatching { stitchInternal(sources) }.getOrElse { error ->
            Log.w(TAG, "特征拼接失败，回退纵向拼接: ${error.message}")
            verticalConcat(sources)
        }
    }

    private fun stitchInternal(sources: List<Bitmap>): Bitmap {
        val targetWidth = min(TARGET_MAX_WIDTH, sources.minOf { it.width })
        val normalized = sources.map { scaleToWidth(it, targetWidth) }
        val owned = normalized.filter { bitmap -> sources.none { it === bitmap } }
        try {
            val count = normalized.size
            val offsetsX = IntArray(count)
            val offsetsY = IntArray(count)
            val matched = BooleanArray(count)

            for (i in 1 until count) {
                val translation = estimateTranslation(normalized[i - 1], normalized[i])
                if (translation != null) {
                    offsetsX[i] = offsetsX[i - 1] + translation.x.roundToInt()
                    offsetsY[i] = offsetsY[i - 1] + translation.y.roundToInt()
                    matched[i] = true
                } else {
                    // 无重叠：直接接在上一张下方
                    offsetsX[i] = offsetsX[i - 1]
                    offsetsY[i] = offsetsY[i - 1] + normalized[i - 1].height
                    matched[i] = false
                }
            }

            var minX = 0
            var maxX = 0
            var minY = 0
            var maxY = 0
            for (i in 0 until count) {
                minX = min(minX, offsetsX[i])
                maxX = max(maxX, offsetsX[i] + normalized[i].width)
                minY = min(minY, offsetsY[i])
                maxY = max(maxY, offsetsY[i] + normalized[i].height)
            }
            val canvasWidth = maxX - minX
            val canvasHeight = maxY - minY
            if (canvasWidth <= 0 || canvasHeight <= 0) return verticalConcat(sources)
            if (canvasWidth.toLong() * canvasHeight > MAX_CANVAS_PIXELS) {
                Log.w(TAG, "画布过大 ${canvasWidth}x$canvasHeight，回退纵向拼接")
                return verticalConcat(sources)
            }

            val canvas = Mat(
                canvasHeight,
                canvasWidth,
                CvType.CV_8UC3,
                Scalar(255.0, 255.0, 255.0)
            )
            try {
                for (i in 0 until count) {
                    val image = bitmapToRgb(normalized[i])
                    try {
                        val rect = Rect(
                            offsetsX[i] - minX,
                            offsetsY[i] - minY,
                            normalized[i].width,
                            normalized[i].height
                        )
                        if (i == 0) {
                            image.copyTo(canvas.submat(rect))
                        } else {
                            val prevRect = Rect(
                                offsetsX[i - 1] - minX,
                                offsetsY[i - 1] - minY,
                                normalized[i - 1].width,
                                normalized[i - 1].height
                            )
                            drawWithBlend(
                                canvas = canvas,
                                image = image,
                                rect = rect,
                                prevRect = prevRect,
                                blend = matched[i],
                                downward = offsetsY[i] >= offsetsY[i - 1]
                            )
                        }
                    } finally {
                        image.release()
                    }
                }
                return matToBitmap(canvas)
            } finally {
                canvas.release()
            }
        } finally {
            owned.forEach { it.recycle() }
        }
    }

    /** 估计"下一帧 → 上一帧"的平移（已换算到归一化图坐标）；失败返回 null。 */
    private fun estimateTranslation(prev: Bitmap, next: Bitmap): Point? {
        val prevSmall = toWorkBitmap(prev)
        val nextSmall = toWorkBitmap(next)
        val prevGray = Mat()
        val nextGray = Mat()
        try {
            bitmapToGray(prevSmall, prevGray)
            bitmapToGray(nextSmall, nextGray)

            val orb = ORB.create(
                2000,
                1.2f,
                8,
                31,
                0,
                2,
                ORB.HARRIS_SCORE,
                31,
                20
            )
            val prevKeyPoints = MatOfKeyPoint()
            val prevDescriptors = Mat()
            val nextKeyPoints = MatOfKeyPoint()
            val nextDescriptors = Mat()
            try {
                orb.detectAndCompute(prevGray, Mat(), prevKeyPoints, prevDescriptors)
                orb.detectAndCompute(nextGray, Mat(), nextKeyPoints, nextDescriptors)
                if (prevDescriptors.empty() || nextDescriptors.empty()) return null

                val matcher = BFMatcher(DescriptorMatcher.BRUTEFORCE_HAMMING)
                val knn = ArrayList<MatOfDMatch>()
                matcher.knnMatch(nextDescriptors, prevDescriptors, knn, 2)

                val nextPoints = ArrayList<Point>()
                val prevPoints = ArrayList<Point>()
                val prevArray = prevKeyPoints.toArray()
                val nextArray = nextKeyPoints.toArray()
                for (pair in knn) {
                    val candidates = pair.toArray()
                    if (candidates.size < 2) continue
                    val best = candidates[0]
                    val second = candidates[1]
                    if (best.distance < RATIO * second.distance) {
                        nextPoints.add(nextArray[best.queryIdx].pt)
                        prevPoints.add(prevArray[best.trainIdx].pt)
                    }
                }
                if (nextPoints.size < MIN_MATCHES) return null

                val src = MatOfPoint2f(*nextPoints.toTypedArray())
                val dst = MatOfPoint2f(*prevPoints.toTypedArray())
                val homography = Calib3d.findHomography(src, dst, Calib3d.RANSAC, 3.0)
                    ?: return null
                try {
                    val h00 = homography.get(0, 0)[0]
                    val h01 = homography.get(0, 1)[0]
                    val h02 = homography.get(0, 2)[0]
                    val h10 = homography.get(1, 0)[0]
                    val h11 = homography.get(1, 1)[0]
                    val h12 = homography.get(1, 2)[0]
                    val h22 = homography.get(2, 2)[0]
                    if (abs(h22) < 1e-6) return null

                    val tx = h02 / h22
                    val ty = h12 / h22
                    val scale = sqrt(abs(h00 * h11 - h01 * h10))
                    val angle = Math.toDegrees(atan2(h10, h00))

                    if (angle !in -MAX_ANGLE..MAX_ANGLE) return null
                    if (scale !in 0.9..1.12) return null

                    val smallHeight = nextGray.rows()
                    val smallWidth = nextGray.cols()
                    if (abs(ty) < smallHeight * 0.03 || abs(ty) > smallHeight * 1.05) return null
                    if (abs(tx) > smallWidth * 0.25) return null
                    // 只处理纵向长图
                    if (abs(ty) < abs(tx)) return null

                    val workScale = nextSmall.width.toDouble() / next.width
                    return Point(tx / workScale, ty / workScale)
                } finally {
                    homography.release()
                }
            } finally {
                prevKeyPoints.release()
                prevDescriptors.release()
                nextKeyPoints.release()
                nextDescriptors.release()
            }
        } finally {
            prevGray.release()
            nextGray.release()
            if (prevSmall !== prev) prevSmall.recycle()
            if (nextSmall !== next) nextSmall.recycle()
        }
    }

    /** 把新图贴到画布：有重叠时按纵向渐变融合，否则整块覆盖。 */
    private fun drawWithBlend(
        canvas: Mat,
        image: Mat,
        rect: Rect,
        prevRect: Rect,
        blend: Boolean,
        downward: Boolean
    ) {
        if (!blend) {
            image.copyTo(canvas.submat(rect))
            return
        }
        val overlap = intersect(rect, prevRect)
        if (overlap == null) {
            image.copyTo(canvas.submat(rect))
            return
        }

        // 重叠区之外的条带直接拷贝
        if (rect.y < overlap.y) {
            val height = overlap.y - rect.y
            image.submat(Rect(0, 0, rect.width, height))
                .copyTo(canvas.submat(Rect(rect.x, rect.y, rect.width, height)))
        }
        val overlapBottom = overlap.y + overlap.height
        if (overlapBottom < rect.y + rect.height) {
            val top = overlapBottom - rect.y
            val height = rect.y + rect.height - overlapBottom
            image.submat(Rect(0, top, rect.width, height))
                .copyTo(canvas.submat(Rect(rect.x, overlapBottom, rect.width, height)))
        }
        if (rect.x < overlap.x) {
            val width = overlap.x - rect.x
            image.submat(Rect(0, 0, width, rect.height))
                .copyTo(canvas.submat(Rect(rect.x, rect.y, width, rect.height)))
        }
        val overlapRight = overlap.x + overlap.width
        if (overlapRight < rect.x + rect.width) {
            val left = overlapRight - rect.x
            val width = rect.x + rect.width - overlapRight
            image.submat(Rect(left, 0, width, rect.height))
                .copyTo(canvas.submat(Rect(overlapRight, rect.y, width, rect.height)))
        }

        blendOverlap(canvas, image, rect, overlap, downward)
    }

    /** 重叠区纵向线性融合：越靠重叠底部，新图权重越高。 */
    private fun blendOverlap(
        canvas: Mat,
        image: Mat,
        rect: Rect,
        overlap: Rect,
        downward: Boolean
    ) {
        val height = overlap.height
        val width = overlap.width
        if (height <= 0 || width <= 0) return

        val canvasRoi = canvas.submat(overlap)
        val imageRoi = image.submat(
            Rect(overlap.x - rect.x, overlap.y - rect.y, width, height)
        )
        val gradient = Mat(height, 1, CvType.CV_32F)
        val newWeight = Mat()
        val oldWeight = Mat()
        val newWeight3 = Mat()
        val oldWeight3 = Mat()
        val oldFloat = Mat()
        val newFloat = Mat()
        val blended = Mat()
        try {
            for (row in 0 until height) {
                val ratio = if (height == 1) 1f else row.toFloat() / (height - 1)
                gradient.put(row, 0, (if (downward) ratio else 1f - ratio).toDouble())
            }
            Core.repeat(gradient, 1, width, newWeight)
            val ones = Mat(height, width, CvType.CV_32F, Scalar(1.0))
            Core.subtract(ones, newWeight, oldWeight)
            ones.release()
            Imgproc.cvtColor(newWeight, newWeight3, Imgproc.COLOR_GRAY2BGR)
            Imgproc.cvtColor(oldWeight, oldWeight3, Imgproc.COLOR_GRAY2BGR)

            canvasRoi.convertTo(oldFloat, CvType.CV_32FC3)
            imageRoi.convertTo(newFloat, CvType.CV_32FC3)
            Core.multiply(oldFloat, oldWeight3, oldFloat)
            Core.multiply(newFloat, newWeight3, newFloat)
            Core.add(oldFloat, newFloat, oldFloat)
            oldFloat.convertTo(blended, CvType.CV_8UC3)
            blended.copyTo(canvasRoi)
        } finally {
            listOf(
                canvasRoi,
                imageRoi,
                gradient,
                newWeight,
                oldWeight,
                newWeight3,
                oldWeight3,
                oldFloat,
                newFloat,
                blended
            ).forEach { it.release() }
        }
    }

    /** 无重叠或算法失败时的兜底：按统一宽度纵向拼接。 */
    fun verticalConcat(sources: List<Bitmap>): Bitmap {
        val targetWidth = min(TARGET_MAX_WIDTH, sources.minOf { it.width }).coerceAtLeast(1)
        val scaled = sources.map { scaleToWidth(it, targetWidth) }
        val owned = scaled.filter { bitmap -> sources.none { it === bitmap } }
        try {
            var scale = 1.0
            val totalHeight = scaled.sumOf { it.height }.toDouble()
            val pixels = targetWidth * totalHeight
            if (pixels > MAX_CANVAS_PIXELS) {
                scale = sqrt(MAX_CANVAS_PIXELS / pixels)
            }
            val outWidth = (targetWidth * scale).roundToInt().coerceAtLeast(1)
            val heightScale = outWidth.toDouble() / targetWidth
            val outHeight = (totalHeight * heightScale).roundToInt().coerceAtLeast(1)
            val output = Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(output)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            var top = 0f
            for (bitmap in scaled) {
                val height = bitmap.height * heightScale.toFloat()
                canvas.drawBitmap(
                    bitmap,
                    null,
                    RectF(0f, top, outWidth.toFloat(), top + height),
                    paint
                )
                top += height
            }
            return output
        } finally {
            owned.forEach { it.recycle() }
        }
    }

    private fun toWorkBitmap(source: Bitmap): Bitmap {
        val maxSide = max(source.width, source.height).toDouble()
        val scale = min(1.0, MATCH_WORK_SIDE / maxSide)
        if (scale >= 1.0) return source
        return Bitmap.createScaledBitmap(
            source,
            (source.width * scale).roundToInt().coerceAtLeast(1),
            (source.height * scale).roundToInt().coerceAtLeast(1),
            true
        )
    }

    private fun scaleToWidth(source: Bitmap, width: Int): Bitmap {
        if (source.width == width) return source
        val height = (source.height * width.toDouble() / source.width)
            .roundToInt()
            .coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, width, height, true)
    }

    private fun bitmapToGray(bitmap: Bitmap, out: Mat) {
        val rgba = Mat()
        try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, out, Imgproc.COLOR_RGBA2GRAY)
        } finally {
            rgba.release()
        }
    }

    private fun bitmapToRgb(bitmap: Bitmap): Mat {
        val rgba = Mat()
        val rgb = Mat()
        try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            return rgb
        } finally {
            rgba.release()
        }
    }

    private fun matToBitmap(rgb: Mat): Bitmap {
        val rgba = Mat()
        try {
            Imgproc.cvtColor(rgb, rgba, Imgproc.COLOR_RGB2RGBA)
            val bitmap = Bitmap.createBitmap(rgb.cols(), rgb.rows(), Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(rgba, bitmap)
            return bitmap
        } finally {
            rgba.release()
        }
    }

    private fun intersect(a: Rect, b: Rect): Rect? {
        val left = max(a.x, b.x)
        val top = max(a.y, b.y)
        val right = min(a.x + a.width, b.x + b.width)
        val bottom = min(a.y + a.height, b.y + b.height)
        if (right <= left || bottom <= top) return null
        return Rect(left, top, right - left, bottom - top)
    }
}
