package com.example.pocketscan.core.imaging

import android.graphics.Bitmap
import android.graphics.PointF
import android.util.Log
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.max
import kotlin.math.min

/**
 * 基于 OpenCV 的文档边框检测。
 *
 * 三路候选：
 *  1. Canny 边缘      —— 纸边与背景对比明显时最准；
 *  2. 白纸颜色分割    —— 低饱和 + 高亮度区域（S<60, V>140），白纸放在杂乱背景上时最准；
 *  3. 自适应阈值      —— 低对比场景兜底。
 *
 * 候选统一按「框内像纸的比例」打分，取最高分；若都不太像纸（<0.55），
 * 回退到面积最大的 Canny 候选，保持对非纸张文档的兼容。
 *
 * 返回结果始终是**原图坐标系**下的 4 个角点（左上、右上、右下、左下）。
 */
object DocumentEdgeDetector {

    private const val TAG = "PocketScanEdge"

    /** 分析前把长边缩到这个尺寸，兼顾速度与精度。 */
    private const val MAX_ANALYSIS_SIDE = 1000.0

    /** 候选四边形面积占整图的比例范围。 */
    private const val MIN_AREA_RATIO = 0.15
    private const val MAX_AREA_RATIO = 0.92

    /** 多边形拟合精度候选值（相对周长），依次放宽。 */
    private val EPSILON_RATIOS = doubleArrayOf(0.02, 0.03, 0.05)

    /** 每路检测最多看多少个轮廓（按面积从大到小）。 */
    private const val MAX_CONTOURS = 12

    /** 白纸判定：饱和度上限、亮度下限。 */
    private const val PAPER_MAX_SATURATION = 60.0
    private const val PAPER_MIN_VALUE = 140.0

    /** 框内纸占比低于此值时，认为不是纸面文档，回退到 Canny 结果。 */
    private const val PAPER_SCORE_THRESHOLD = 0.55

    private val loaded: Boolean by lazy { loadOpenCv() }

    private fun loadOpenCv(): Boolean = runCatching {
        if (!OpenCVLoader.initLocal()) {
            System.loadLibrary("opencv_java4")
        }
        true
    }.getOrElse { error ->
        Log.w(TAG, "OpenCV 初始化失败: ${error.message}")
        false
    }

    fun isAvailable(): Boolean = loaded

    private data class Candidate(
        val quad: List<Point>,
        val area: Double,
        val source: String,
        val paperScore: Double
    )

    fun detect(bitmap: Bitmap): List<PointF>? {
        if (!loaded) {
            Log.w(TAG, "OpenCV 不可用，跳过自动边框检测")
            return null
        }
        if (bitmap.width < 64 || bitmap.height < 64) return null

        val scale = min(
            1.0,
            MAX_ANALYSIS_SIDE / max(bitmap.width, bitmap.height).toDouble()
        )
        // 先缩放位图再转 Mat：避免对 12MP 原图分配一整张 ARGB_8888 Mat
        val analysis = if (scale < 1.0) {
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).toInt().coerceAtLeast(1),
                (bitmap.height * scale).toInt().coerceAtLeast(1),
                true
            )
        } else {
            bitmap
        }

        val work = Mat()
        val gray = Mat()
        val blurred = Mat()
        val hsv = Mat()
        val rgb = Mat()
        val paperMask = Mat()
        val scratch = Mat()
        val k3 = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))
        val k9 = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(9.0, 9.0))
        val k15 = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(15.0, 15.0))
        val k11 = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(11.0, 11.0))

        try {
            Utils.bitmapToMat(analysis, work)
            Imgproc.cvtColor(work, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.GaussianBlur(gray, blurred, Size(5.0, 5.0), 0.0)
            // bitmapToMat 给的是 RGBA，openCV Java 没有 COLOR_RGBA2HSV，先转 RGB
            Imgproc.cvtColor(work, rgb, Imgproc.COLOR_RGBA2RGB)
            Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV)
            Core.inRange(
                hsv,
                Scalar(0.0, 0.0, PAPER_MIN_VALUE),
                Scalar(180.0, PAPER_MAX_SATURATION, 255.0),
                paperMask
            )

            val frameArea = work.cols().toDouble() * work.rows().toDouble()
            val candidates = ArrayList<Candidate>()

            // 1) Canny
            Imgproc.Canny(blurred, scratch, 60.0, 180.0, 3, false)
            Imgproc.morphologyEx(scratch, scratch, Imgproc.MORPH_CLOSE, k3)
            collect(scratch, Imgproc.RETR_LIST, "Canny", frameArea, paperMask, k11, candidates)

            // 2) 白纸颜色分割
            val paperPass = Mat()
            try {
                Imgproc.morphologyEx(paperMask, paperPass, Imgproc.MORPH_OPEN, k9)
                Imgproc.morphologyEx(paperPass, paperPass, Imgproc.MORPH_CLOSE, k15)
                collect(
                    paperPass,
                    Imgproc.RETR_EXTERNAL,
                    "白纸分割",
                    frameArea,
                    paperMask,
                    k11,
                    candidates
                )
            } finally {
                paperPass.release()
            }

            // 3) 自适应阈值
            Imgproc.adaptiveThreshold(
                blurred,
                scratch,
                255.0,
                Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                Imgproc.THRESH_BINARY,
                31,
                10.0
            )
            Imgproc.morphologyEx(scratch, scratch, Imgproc.MORPH_CLOSE, k3)
            collect(scratch, Imgproc.RETR_LIST, "自适应阈值", frameArea, paperMask, k11, candidates)

            if (candidates.isEmpty()) {
                Log.d(TAG, "未找到四角边框，沿用默认裁剪框")
                return null
            }

            val ranked = candidates.sortedWith(
                compareByDescending<Candidate> { it.paperScore }.thenByDescending { it.area }
            )
            var best = ranked.first()

            if (best.paperScore < PAPER_SCORE_THRESHOLD) {
                val cannyBest = candidates.filter { it.source == "Canny" }.maxByOrNull { it.area }
                if (cannyBest != null) {
                    best = cannyBest
                    Log.d(TAG, "框内纸占比偏低，回退到 Canny 候选")
                }
            }

            if (coversWholeFrame(best.quad, work.cols(), work.rows())) {
                Log.d(TAG, "最大四边形贴合整幅图，疑似照片边框，忽略")
                return null
            }

            val inverseX = bitmap.width.toDouble() / work.cols()
            val inverseY = bitmap.height.toDouble() / work.rows()
            val ordered = orderCorners(best.quad)
            Log.d(
                TAG,
                "检测到边框[${best.source} paper=${String.format("%.2f", best.paperScore)}]: " +
                    ordered.joinToString(" ") {
                        String.format("(%.0f,%.0f)", it.x * inverseX, it.y * inverseY)
                    }
            )
            return ordered.map {
                PointF((it.x * inverseX).toFloat(), (it.y * inverseY).toFloat())
            }
        } catch (error: Throwable) {
            Log.w(TAG, "边框检测异常: ${error.message}")
            return null
        } finally {
            work.release()
            gray.release()
            blurred.release()
            hsv.release()
            rgb.release()
            paperMask.release()
            scratch.release()
            k3.release()
            k9.release()
            k15.release()
            k11.release()
            if (analysis !== bitmap) analysis.recycle()
        }
    }

    /** 从二值掩码里挑出候选四边形，并计算每个框内的「像纸比例」。 */
    private fun collect(
        mask: Mat,
        retrievalMode: Int,
        source: String,
        frameArea: Double,
        paperMask: Mat,
        erodeKernel: Mat,
        out: MutableList<Candidate>
    ) {
        val hierarchy = Mat()
        val contours = ArrayList<MatOfPoint>()
        try {
            Imgproc.findContours(
                mask,
                contours,
                hierarchy,
                retrievalMode,
                Imgproc.CHAIN_APPROX_SIMPLE
            )
            contours
                .sortedByDescending { Imgproc.contourArea(it) }
                .take(MAX_CONTOURS)
                .forEach { contour ->
                    val area = Imgproc.contourArea(contour)
                    if (area < frameArea * MIN_AREA_RATIO || area > frameArea * MAX_AREA_RATIO) {
                        return@forEach
                    }
                    val curve = MatOfPoint2f(*contour.toArray())
                    val approx = MatOfPoint2f()
                    try {
                        val perimeter = Imgproc.arcLength(curve, true)
                        for (epsilon in EPSILON_RATIOS) {
                            Imgproc.approxPolyDP(curve, approx, epsilon * perimeter, true)
                            val points = approx.toArray()
                            if (points.size == 4 && isConvex(points)) {
                                out.add(
                                    Candidate(
                                        quad = points.toList(),
                                        area = area,
                                        source = source,
                                        paperScore = paperScore(points, paperMask, erodeKernel)
                                    )
                                )
                                break
                            }
                        }
                    } finally {
                        curve.release()
                        approx.release()
                    }
                }
        } finally {
            hierarchy.release()
            contours.forEach { it.release() }
        }
    }

    /** 框内（略微内缩）像素中满足「白纸」条件的比例。 */
    private fun paperScore(points: Array<Point>, paperMask: Mat, erodeKernel: Mat): Double {
        val roi = Mat.zeros(paperMask.size(), paperMask.type())
        try {
            val polygon = MatOfPoint(*points)
            try {
                Imgproc.fillPoly(roi, listOf(polygon), Scalar(255.0))
            } finally {
                polygon.release()
            }
            Imgproc.erode(roi, roi, erodeKernel)
            if (Core.countNonZero(roi) == 0) return 0.0
            return Core.mean(paperMask, roi).`val`[0] / 255.0
        } finally {
            roi.release()
        }
    }

    private fun isConvex(points: Array<Point>): Boolean {
        val mat = MatOfPoint(*points)
        return try {
            Imgproc.isContourConvex(mat)
        } finally {
            mat.release()
        }
    }

    /** 判断四边形是否几乎贴着画面四边，这类通常是照片外框而非文档。 */
    private fun coversWholeFrame(points: List<Point>, width: Int, height: Int): Boolean {
        var minX = Double.MAX_VALUE
        var minY = Double.MAX_VALUE
        var maxX = -1.0
        var maxY = -1.0
        points.forEach {
            minX = min(minX, it.x)
            minY = min(minY, it.y)
            maxX = max(maxX, it.x)
            maxY = max(maxY, it.y)
        }
        return minX < width * 0.01 &&
            minY < height * 0.01 &&
            maxX > width * 0.99 &&
            maxY > height * 0.99
    }

    /** 排序成 左上、右上、右下、左下。 */
    private fun orderCorners(points: List<Point>): List<Point> {
        require(points.size == 4) { "需要 4 个角点" }
        val sums = points.map { it.x + it.y }
        val diffs = points.map { it.y - it.x }
        val topLeft = points[sums.indexOf(sums.min())]
        val bottomRight = points[sums.indexOf(sums.max())]
        val topRight = points[diffs.indexOf(diffs.min())]
        val bottomLeft = points[diffs.indexOf(diffs.max())]
        return listOf(topLeft, topRight, bottomRight, bottomLeft)
    }
}
