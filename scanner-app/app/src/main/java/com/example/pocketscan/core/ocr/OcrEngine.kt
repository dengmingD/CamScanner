package com.example.pocketscan.core.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.example.pocketscan.core.imaging.DocumentEdgeDetector
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.RotatedRect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 一行识别结果。 */
data class OcrLine(
    val text: String,
    val confidence: Float
)

/**
 * 基于 PP-OCRv4（ONNX）的本地文字识别。
 *
 * 模型：det.onnx（DBNet 检测）、rec.onnx（CRNN 识别）、keys.txt（字典），
 * 均来自 RapidAI/RapidOCR，放在 assets/ocr 下。
 *
 * 流程：检测得到文本行四边形 → 透视裁剪 → 逐行识别 → CTC 解码。
 * 只输出去重后的文本行，不含坐标（当前用于「识别 + 复制」）。
 */
object OcrEngine {

    private const val TAG = "PocketScanOcr"

    private const val DET_MODEL = "ocr/det.onnx"
    private const val REC_MODEL = "ocr/rec.onnx"
    private const val DICT = "ocr/keys.txt"

    private const val DET_MAX_SIDE = 960
    private const val DET_BINARY_THRESHOLD = 0.3f
    private const val DET_BOX_THRESHOLD = 0.5f
    private const val DET_UNCLIP_RATIO = 1.6f

    private const val REC_HEIGHT = 48
    private const val REC_MAX_WIDTH = 480

    private val detMean = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val detStd = floatArrayOf(0.229f, 0.224f, 0.225f)

    private var environment: OrtEnvironment? = null
    private var detSession: OrtSession? = null
    private var recSession: OrtSession? = null
    private var detInputName: String = "x"
    private var recInputName: String = "x"
    private var dictionary: List<String> = emptyList()
    private var loaded: Boolean = false

    /** 首次调用会加载模型，约 300~600ms。 */
    @Synchronized
    fun isReady(context: Context): Boolean {
        if (loaded) return true
        return runCatching {
            val env = OrtEnvironment.getEnvironment()
            val options = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(4)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            val det = env.createSession(readAsset(context, DET_MODEL), options)
            val rec = env.createSession(readAsset(context, REC_MODEL), options)
            val keys = context.assets.open(DICT).bufferedReader().readLines()
                .let { lines ->
                    // 只去掉文件末尾换行产生的空串，保留可能存在的空格字符行
                    if (lines.isNotEmpty() && lines.last().isEmpty()) lines.dropLast(1) else lines
                }

            environment = env
            detSession = det
            recSession = rec
            dictionary = keys
            detInputName = det.inputNames.first()
            recInputName = rec.inputNames.first()
            loaded = true
            Log.d(TAG, "模型就绪 dict=${keys.size} detIn=$detInputName recIn=$recInputName")
            true
        }.getOrElse { error ->
            Log.w(TAG, "模型加载失败: ${error.message}")
            false
        }
    }

    /** 识别整页，按阅读顺序返回文本行。 */
    fun recognize(context: Context, bitmap: Bitmap): List<OcrLine> {
        if (!DocumentEdgeDetector.isAvailable()) {
            Log.w(TAG, "OpenCV 不可用，跳过识别")
            return emptyList()
        }
        if (!isReady(context)) return emptyList()
        val env = environment ?: return emptyList()
        val det = detSession ?: return emptyList()
        val rec = recSession ?: return emptyList()

        val rgba = Mat()
        val bgr = Mat()
        try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
            val boxes = detect(env, det, bgr)
            if (boxes.isEmpty()) {
                Log.d(TAG, "未检测到文本行")
                return emptyList()
            }
            val lines = ArrayList<OcrLine>(boxes.size)
            boxes.forEach { quad ->
                val line = recognizeLine(env, rec, bgr, quad)
                if (line != null && line.text.isNotBlank()) lines.add(line)
            }
            Log.d(TAG, "识别完成 框=${boxes.size} 有效=${lines.size}")
            return lines
        } catch (error: Throwable) {
            Log.w(TAG, "识别失败: ${error.message}")
            return emptyList()
        } finally {
            rgba.release()
            bgr.release()
        }
    }

    // ---------- 检测 ----------

    private fun detect(env: OrtEnvironment, session: OrtSession, bgr: Mat): List<Array<Point>> {
        val srcH = bgr.rows()
        val srcW = bgr.cols()
        val ratio = min(DET_MAX_SIDE.toDouble() / max(srcH, srcW), 1.0)
        val resizedH = max((srcH * ratio / 32).roundToInt() * 32, 32)
        val resizedW = max((srcW * ratio / 32).roundToInt() * 32, 32)

        val resized = Mat()
        Imgproc.resize(bgr, resized, Size(resizedW.toDouble(), resizedH.toDouble()))
        val input = toChw(resized, detMean, detStd)
        resized.release()

        val probs = FloatArray(resizedH * resizedW)
        val tensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(input),
            longArrayOf(1, 3, resizedH.toLong(), resizedW.toLong())
        )
        try {
            session.run(mapOf(detInputName to tensor)).use { result ->
                val output = result.get(0) as OnnxTensor
                output.floatBuffer.get(probs)
            }
        } finally {
            tensor.close()
        }

        // 二值化 → 轮廓
        val mask = Mat(resizedH, resizedW, CvType.CV_8UC1)
        val maskBytes = ByteArray(resizedH * resizedW)
        for (i in probs.indices) {
            maskBytes[i] = if (probs[i] > DET_BINARY_THRESHOLD) 255.toByte() else 0
        }
        mask.put(0, 0, maskBytes)

        val contours = ArrayList<MatOfPoint>()
        val hierarchy = Mat()
        Imgproc.findContours(
            mask,
            contours,
            hierarchy,
            Imgproc.RETR_LIST,
            Imgproc.CHAIN_APPROX_SIMPLE
        )

        val probMat = Mat(resizedH, resizedW, CvType.CV_32FC1)
        probMat.put(0, 0, probs)

        val scaleX = srcW.toDouble() / resizedW
        val scaleY = srcH.toDouble() / resizedH
        val boxes = ArrayList<Array<Point>>()

        contours.forEach { contour ->
            try {
                if (Imgproc.contourArea(contour) < 8.0) return@forEach
                val curve = MatOfPoint2f(*contour.toArray())
                val rect = Imgproc.minAreaRect(curve)
                curve.release()

                val width = rect.size.width
                val height = rect.size.height
                if (min(width, height) < 3.0) return@forEach

                // 轮廓内的平均概率作为置信度；用包围盒会被斜框的背景稀释
                val region = Mat.zeros(resizedH, resizedW, CvType.CV_8UC1)
                Imgproc.drawContours(region, listOf(contour), -1, Scalar(255.0), -1)
                val score = Core.mean(probMat, region).`val`[0]
                region.release()
                if (score < DET_BOX_THRESHOLD) return@forEach

                // 外扩：面积/周长 × 系数，把文字周围留白包进来
                val area = width * height
                val perimeter = 2.0 * (width + height)
                val distance = if (perimeter > 0) area * DET_UNCLIP_RATIO / perimeter else 0.0
                val expanded = RotatedRect(
                    rect.center,
                    Size(width + distance * 2, height + distance * 2),
                    rect.angle
                )
                val points = arrayOfNulls<Point>(4)
                expanded.points(points)
                val quad = arrayOf(
                    Point(points[0]!!.x * scaleX, points[0]!!.y * scaleY),
                    Point(points[1]!!.x * scaleX, points[1]!!.y * scaleY),
                    Point(points[2]!!.x * scaleX, points[2]!!.y * scaleY),
                    Point(points[3]!!.x * scaleX, points[3]!!.y * scaleY)
                )
                boxes.add(orderQuad(quad))
            } catch (error: Throwable) {
                Log.w(TAG, "候选框处理异常: ${error.message}")
            }
        }

        contours.forEach { it.release() }
        hierarchy.release()
        mask.release()

        // 按阅读顺序：先上后下，同一行从左到右
        return boxes.sortedWith(
            compareBy<Array<Point>> { it[0].y }
                .thenBy { it[0].x }
        )
    }

    // ---------- 识别 ----------

    private fun recognizeLine(
        env: OrtEnvironment,
        session: OrtSession,
        bgr: Mat,
        quad: Array<Point>
    ): OcrLine? {
        val (topLeft, topRight, bottomRight, bottomLeft) = quad
        val widthTop = distance(topLeft, topRight)
        val widthBottom = distance(bottomLeft, bottomRight)
        val heightLeft = distance(topLeft, bottomLeft)
        val heightRight = distance(topRight, bottomRight)
        val boxWidth = max(widthTop, widthBottom)
        val boxHeight = max(heightLeft, heightRight)
        if (boxWidth < 4 || boxHeight < 4) return null

        val dstWidth = (REC_HEIGHT * boxWidth / boxHeight).roundToInt()
            .coerceIn(REC_HEIGHT / 2, REC_MAX_WIDTH)

        val srcPoints = MatOfPoint2f(topLeft, topRight, bottomRight, bottomLeft)
        val dstPoints = MatOfPoint2f(
            Point(0.0, 0.0),
            Point(dstWidth - 1.0, 0.0),
            Point(dstWidth - 1.0, (REC_HEIGHT - 1).toDouble()),
            Point(0.0, (REC_HEIGHT - 1).toDouble())
        )
        val matrix = Imgproc.getPerspectiveTransform(srcPoints, dstPoints)
        val cropped = Mat()
        try {
            Imgproc.warpPerspective(
                bgr,
                cropped,
                matrix,
                Size(dstWidth.toDouble(), REC_HEIGHT.toDouble()),
                Imgproc.INTER_LINEAR,
                Core.BORDER_REPLICATE
            )
            val input = toChw(cropped, null, null)
            val tensor = OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(input),
                longArrayOf(1, 3, REC_HEIGHT.toLong(), dstWidth.toLong())
            )
            val decoded = try {
                session.run(mapOf(recInputName to tensor)).use { result ->
                    decodeCtc((result.get(0) as OnnxTensor))
                }
            } finally {
                tensor.close()
            }
            return if (decoded.first.isBlank()) null else OcrLine(decoded.first, decoded.second)
        } finally {
            srcPoints.release()
            dstPoints.release()
            matrix.release()
            cropped.release()
        }
    }

    /** CTC 解码：取每步最大类别，去重、去 blank，再查字典。 */
    private fun decodeCtc(output: OnnxTensor): Pair<String, Float> {
        val shape = output.info.shape
        val steps = shape[shape.size - 2].toInt()
        val classes = shape[shape.size - 1].toInt()
        val data = FloatArray(steps * classes)
        output.floatBuffer.get(data)

        val builder = StringBuilder()
        var previous = -1
        var confidenceSum = 0f
        var confidenceCount = 0
        val dictSize = dictionary.size

        for (t in 0 until steps) {
            val offset = t * classes
            var bestIndex = 0
            var bestValue = data[offset]
            for (c in 1 until classes) {
                val value = data[offset + c]
                if (value > bestValue) {
                    bestValue = value
                    bestIndex = c
                }
            }
            if (bestIndex != 0 && bestIndex != previous) {
                val dictIndex = bestIndex - 1
                when {
                    dictIndex < dictSize -> {
                        builder.append(dictionary[dictIndex])
                        confidenceSum += bestValue
                        confidenceCount++
                    }
                    dictIndex == dictSize -> {
                        builder.append(' ')
                        confidenceSum += bestValue
                        confidenceCount++
                    }
                }
            }
            previous = bestIndex
        }
        val confidence = if (confidenceCount > 0) confidenceSum / confidenceCount else 0f
        return builder.toString() to confidence
    }

    // ---------- 工具 ----------

    /** HWC(BGR) → CHW 归一化。mean/std 为空时按识别模型的 0.5 归一化。 */
    private fun toChw(mat: Mat, mean: FloatArray?, std: FloatArray?): FloatArray {
        val height = mat.rows()
        val width = mat.cols()
        val pixels = ByteArray(height * width * 3)
        mat.get(0, 0, pixels)
        val plane = height * width
        val output = FloatArray(3 * plane)
        for (i in 0 until plane) {
            val b = (pixels[i * 3].toInt() and 0xFF) / 255f
            val g = (pixels[i * 3 + 1].toInt() and 0xFF) / 255f
            val r = (pixels[i * 3 + 2].toInt() and 0xFF) / 255f
            if (mean != null && std != null) {
                output[i] = (r - mean[0]) / std[0]
                output[plane + i] = (g - mean[1]) / std[1]
                output[plane * 2 + i] = (b - mean[2]) / std[2]
            } else {
                output[i] = (r - 0.5f) / 0.5f
                output[plane + i] = (g - 0.5f) / 0.5f
                output[plane * 2 + i] = (b - 0.5f) / 0.5f
            }
        }
        return output
    }

    private fun distance(a: Point, b: Point): Double {
        val dx = a.x - b.x
        val dy = a.y - b.y
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    /** 把任意顺序的四个点排成 左上、右上、右下、左下。 */
    private fun orderQuad(points: Array<Point>): Array<Point> {
        val sums = points.map { it.x + it.y }
        val diffs = points.map { it.y - it.x }
        val topLeft = points[sums.indexOf(sums.min())]
        val bottomRight = points[sums.indexOf(sums.max())]
        val topRight = points[diffs.indexOf(diffs.min())]
        val bottomLeft = points[diffs.indexOf(diffs.max())]
        return arrayOf(topLeft, topRight, bottomRight, bottomLeft)
    }

    private fun readAsset(context: Context, path: String): ByteArray =
        context.assets.open(path).use { it.readBytes() }
}
