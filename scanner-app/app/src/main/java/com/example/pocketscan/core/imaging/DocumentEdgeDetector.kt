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
import org.opencv.imgproc.LineSegmentDetector
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 基于 OpenCV 的文档边框检测。
 *
 * 四路候选：
 *  1. Canny 边缘      —— 纸边与背景对比明显时最准；
 *  2. 白纸颜色分割    —— 低饱和 + 高亮度区域（S<60, V>140），白纸放在杂乱背景上时最准；
 *  3. 自适应阈值      —— 低对比场景兜底；
 *  4. 直线段分组      —— LSD 检测线段后按主方向分成两组，各取最外侧两条求交，
 *                        对弱边缘、弯曲边、局部遮挡更鲁棒（对应扫描全能王的 EDLines 路线）。
 *
 * 候选统一按「框内像纸的比例」打分，取最高分；若都不太像纸（<0.55），
 * 回退到面积最大的 Canny 候选，保持对非纸张文档的兼容。
 *
 * 最终四边形会沿各边向外扩 [EXPAND_RATIO]，避免拟合线压住纸边导致裁切。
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

    /** 直线段的最短长度，占画面短边的比例。 */
    private const val MIN_LINE_LENGTH_RATIO = 0.12

    /** 线段与主方向的夹角容差（弧度），约 22°。 */
    private const val LINE_ANGLE_TOLERANCE = 0.38

    /** 线段到参考边的最大垂距，占画面短边比例。 */
    private const val LINE_DISTANCE_RATIO = 0.03

    /** 最终四边形沿边外扩的比例，占画面短边。 */
    private const val EXPAND_RATIO = 0.012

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

            // 4) 直线段分组：LSD → 按主方向分组 → 四线求交
            collectFromLines(blurred, frameArea, paperMask, k11, candidates)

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
            val pad = min(work.cols(), work.rows()) * EXPAND_RATIO
            val expanded = expandQuad(best.quad, pad, work.cols(), work.rows())
            val ordered = orderCorners(expanded)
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

    /** 一条检测到的直线段。 */
    private data class Segment(
        val x1: Double,
        val y1: Double,
        val x2: Double,
        val y2: Double,
        val length: Double,
        val angle: Double
    ) {
        val midX: Double get() = (x1 + x2) / 2.0
        val midY: Double get() = (y1 + y2) / 2.0
    }

    /**
     * 第 4 路：直线段精修。
     *
     * 先用白纸掩码取一个粗略四边形作参考，再用 LSD 检出的直线段逐边替换：
     * 方向平行、距离在容差内、长度最长的那条。找不到就保留参考边，
     * 所以结果不会比白纸分割更差，但边界来自真实纸边的直线拟合，更贴合。
     *
     * 不用"取最外侧直线"的方案，是因为桌面边缘、屏幕边框这类强直线
     * 往往比纸张边缘更靠外，会把框带跑。
     */
    private fun collectFromLines(
        gray: Mat,
        frameArea: Double,
        paperMask: Mat,
        erodeKernel: Mat,
        out: MutableList<Candidate>
    ) {
        val reference = referenceQuad(paperMask) ?: return
        val lines = Mat()
        val detector: LineSegmentDetector = Imgproc.createLineSegmentDetector(Imgproc.LSD_REFINE_STD)
        try {
            detector.detect(gray, lines)
            if (lines.rows() < 2) return

            val minLength = min(gray.cols(), gray.rows()) * MIN_LINE_LENGTH_RATIO * 0.5
            val segments = ArrayList<Segment>(lines.rows())
            for (i in 0 until lines.rows()) {
                val v = lines.get(i, 0) ?: continue
                val dx = v[2] - v[0]
                val dy = v[3] - v[1]
                val length = hypot(dx, dy)
                if (length < minLength) continue
                segments.add(Segment(v[0], v[1], v[2], v[3], length, atan2(dy, dx)))
            }
            if (segments.isEmpty()) return

            val refined = refineQuad(reference, segments, gray.cols(), gray.rows()) ?: return
            if (!isInsideFrame(refined, gray.cols(), gray.rows())) return
            val area = polygonArea(refined)
            if (area < frameArea * MIN_AREA_RATIO || area > frameArea * MAX_AREA_RATIO) return
            val array = refined.toTypedArray()
            if (!isConvex(array)) return

            out.add(
                Candidate(
                    quad = refined,
                    area = area,
                    source = "直线精修",
                    paperScore = paperScore(array, paperMask, erodeKernel)
                )
            )
        } finally {
            lines.release()
            detector.clear()
        }
    }

    /** 白纸掩码最大轮廓的近似四边形，作为精修参考。 */
    private fun referenceQuad(paperMask: Mat): List<Point>? {
        val opened = Mat()
        val closed = Mat()
        val hierarchy = Mat()
        val openKernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(9.0, 9.0))
        val closeKernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(15.0, 15.0))
        val contours = ArrayList<MatOfPoint>()
        try {
            Imgproc.morphologyEx(paperMask, opened, Imgproc.MORPH_OPEN, openKernel)
            Imgproc.morphologyEx(opened, closed, Imgproc.MORPH_CLOSE, closeKernel)
            Imgproc.findContours(
                closed,
                contours,
                hierarchy,
                Imgproc.RETR_EXTERNAL,
                Imgproc.CHAIN_APPROX_SIMPLE
            )
            val largest = contours.maxByOrNull { Imgproc.contourArea(it) } ?: return null
            val curve = MatOfPoint2f(*largest.toArray())
            val approx = MatOfPoint2f()
            try {
                val perimeter = Imgproc.arcLength(curve, true)
                for (epsilon in EPSILON_RATIOS) {
                    Imgproc.approxPolyDP(curve, approx, epsilon * perimeter, true)
                    val points = approx.toArray()
                    if (points.size == 4 && isConvex(points)) {
                        return orderCorners(points.toList())
                    }
                }
                return null
            } finally {
                curve.release()
                approx.release()
            }
        } finally {
            opened.release()
            closed.release()
            hierarchy.release()
            openKernel.release()
            closeKernel.release()
            contours.forEach { it.release() }
        }
    }

    /** 一条参考边：起点、方向、长度。 */
    private data class RefEdge(val from: Point, val to: Point) {
        val dx: Double = to.x - from.x
        val dy: Double = to.y - from.y
        val length: Double = hypot(dx, dy)
        val angle: Double = atan2(dy, dx)
    }

    /**
     * 四条参考边各自替换为最贴合的直线段后再求交。
     * 角点 i 是边 (i-1) 与边 i 的交点，与 [orderCorners] 的顺序一致。
     */
    private fun refineQuad(
        reference: List<Point>,
        segments: List<Segment>,
        width: Int,
        height: Int
    ): List<Point>? {
        val edges = (0 until 4).map { RefEdge(reference[it], reference[(it + 1) % 4]) }
        val tolerance = min(width, height) * LINE_DISTANCE_RATIO
        val chosen = edges.map { matchSegment(it, segments, tolerance) }

        val result = ArrayList<Point>(4)
        for (i in 0 until 4) {
            result.add(intersect(chosen[(i + 3) % 4], chosen[i]) ?: reference[i])
        }
        return result
    }

    /** 找与参考边方向一致、距离在容差内、长度最长的线段；找不到就用参考边本身。 */
    private fun matchSegment(edge: RefEdge, segments: List<Segment>, tolerance: Double): Segment {
        var best: Segment? = null
        var bestLength = 0.0
        segments.forEach { segment ->
            val delta = normalizeAngle(normalizeAngle(segment.angle) - normalizeAngle(edge.angle))
            if (abs(delta) > LINE_ANGLE_TOLERANCE * 0.8) return@forEach
            if (pointLineDistance(segment.midX, segment.midY, edge) > tolerance) return@forEach
            if (segment.length > bestLength) {
                bestLength = segment.length
                best = segment
            }
        }
        return best ?: Segment(edge.from.x, edge.from.y, edge.to.x, edge.to.y, edge.length, edge.angle)
    }

    /** 点到参考边所在直线的距离。 */
    private fun pointLineDistance(x: Double, y: Double, edge: RefEdge): Double {
        if (edge.length < 1e-6) return Double.MAX_VALUE
        return abs(edge.dy * (x - edge.from.x) - edge.dx * (y - edge.from.y)) / edge.length
    }

    /** 把角度归一到 [-π/2, π/2)，因为直线的 θ 与 θ+π 等价。 */
    private fun normalizeAngle(angle: Double): Double {
        var value = angle % PI
        if (value >= PI / 2) value -= PI
        if (value < -PI / 2) value += PI
        return value
    }

    /** 两条参数直线的交点，平行时返回 null。 */
    private fun intersect(a: Segment, b: Segment): Point? {
        val dx1 = a.x2 - a.x1
        val dy1 = a.y2 - a.y1
        val dx2 = b.x2 - b.x1
        val dy2 = b.y2 - b.y1
        val denominator = dx1 * dy2 - dy1 * dx2
        if (abs(denominator) < 1e-6) return null
        val t = ((b.x1 - a.x1) * dy2 - (b.y1 - a.y1) * dx2) / denominator
        return Point(a.x1 + t * dx1, a.y1 + t * dy1)
    }

    /** 允许角点小幅越界（10%），超出太多视为拟合失败。 */
    private fun isInsideFrame(points: List<Point>, width: Int, height: Int): Boolean {
        val marginX = width * 0.1
        val marginY = height * 0.1
        return points.all {
            it.x >= -marginX && it.x <= width + marginX &&
                it.y >= -marginY && it.y <= height + marginY
        }
    }

    /** 鞋带公式求多边形面积。 */
    private fun polygonArea(points: List<Point>): Double {
        var sum = 0.0
        for (i in points.indices) {
            val current = points[i]
            val next = points[(i + 1) % points.size]
            sum += current.x * next.y - next.x * current.y
        }
        return abs(sum) / 2.0
    }

    /**
     * 沿四条边向外平移 [pad]，再求相邻偏移线的交点。
     *
     * 顺时针四边形的外法向为边方向的 (dy, -dx)，对应扫描全能王
     * native 侧的 `adjustCorners` / `expand_polygon`：拟合线通常压在纸边内侧，
     * 外扩一点能减少裁切损失。
     */
    private fun expandQuad(points: List<Point>, pad: Double, width: Int, height: Int): List<Point> {
        if (pad <= 0.0) return points
        val ordered = orderCorners(points)
        val result = ArrayList<Point>(4)
        for (i in 0 until 4) {
            val previous = ordered[(i + 3) % 4]
            val current = ordered[i]
            val next = ordered[(i + 1) % 4]

            val incoming = unit(current.x - previous.x, current.y - previous.y)
            val outgoing = unit(next.x - current.x, next.y - current.y)
            val normalIn = Point(incoming.y, -incoming.x)
            val normalOut = Point(outgoing.y, -outgoing.x)

            val startIn = Point(
                current.x + normalIn.x * pad,
                current.y + normalIn.y * pad
            )
            val startOut = Point(
                current.x + normalOut.x * pad,
                current.y + normalOut.y * pad
            )
            val lineIn = Segment(
                startIn.x, startIn.y,
                startIn.x + incoming.x, startIn.y + incoming.y,
                1.0, 0.0
            )
            val lineOut = Segment(
                startOut.x, startOut.y,
                startOut.x + outgoing.x, startOut.y + outgoing.y,
                1.0, 0.0
            )
            val corner = intersect(lineIn, lineOut) ?: current
            result.add(
                Point(
                    corner.x.coerceIn(0.0, width.toDouble()),
                    corner.y.coerceIn(0.0, height.toDouble())
                )
            )
        }
        return result
    }

    private fun unit(dx: Double, dy: Double): Point {
        val length = hypot(dx, dy)
        return if (length < 1e-6) Point(0.0, 0.0) else Point(dx / length, dy / length)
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
