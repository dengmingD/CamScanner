package com.example.pocketscan.core.imaging

import android.graphics.Bitmap
import android.util.Log
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc
import kotlin.math.max

/**
 * 拍照后的轻量画质检查。
 *
 * 扫描全能王这一层靠 native 模型做手指、摩尔纹、杂物检测，
 * 这里用 OpenCV 做成本最低的两项：模糊、反光。
 *
 * 两项都不命中时返回 null，调用方直接进入保存流程。
 */
object QualityChecker {

    private const val TAG = "PocketScanQuality"

    enum class Issue(val message: String) {
        BLURRY("照片偏模糊，建议重拍"),
        GLARE("检测到明显反光，建议换个角度")
    }

    /** 分析前把长边压到这个尺寸，保证在百毫秒级完成。 */
    private const val MAX_ANALYSIS_SIDE = 800.0

    /** 拉普拉斯方差低于此值判为模糊。清晰文档通常在 200 以上。 */
    private const val BLUR_VARIANCE_THRESHOLD = 50.0

    /** 过曝区域占画面比例超过此值判为反光。 */
    private const val GLARE_AREA_RATIO = 0.05

    /** 过曝判定：亮度下限、饱和度上限。 */
    private const val GLARE_MIN_VALUE = 252.0
    private const val GLARE_MAX_SATURATION = 25.0

    fun check(source: Bitmap): Issue? {
        if (!DocumentEdgeDetector.isAvailable()) return null
        return runCatching { doCheck(source) }.getOrElse { error ->
            Log.w(TAG, "画质检查失败: ${error.message}")
            null
        }
    }

    private fun doCheck(source: Bitmap): Issue? {
        val scale = minOf(1.0, MAX_ANALYSIS_SIDE / max(source.width, source.height))
        val work = if (scale < 1.0) {
            Bitmap.createScaledBitmap(
                source,
                (source.width * scale).toInt().coerceAtLeast(1),
                (source.height * scale).toInt().coerceAtLeast(1),
                true
            )
        } else {
            source
        }

        val rgba = Mat()
        val gray = Mat()
        val laplacian = Mat()
        val mean = MatOfDouble()
        val deviation = MatOfDouble()
        val rgb = Mat()
        val hsv = Mat()
        val glareMask = Mat()
        try {
            Utils.bitmapToMat(work, rgba)
            Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)

            // 模糊：拉普拉斯响应越集中，方差越小
            Imgproc.Laplacian(gray, laplacian, CvType.CV_64F)
            Core.meanStdDev(laplacian, mean, deviation)
            val std = deviation.toArray()
            val variance = if (std.isEmpty()) 0.0 else std[0] * std[0]
            if (variance < BLUR_VARIANCE_THRESHOLD) return Issue.BLURRY

            // 反光：接近纯白且几乎无饱和度的区域占比
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV)
            Core.inRange(
                hsv,
                Scalar(0.0, 0.0, GLARE_MIN_VALUE),
                Scalar(180.0, GLARE_MAX_SATURATION, 255.0),
                glareMask
            )
            val total = work.width.toDouble() * work.height
            if (total > 0 && Core.countNonZero(glareMask) / total > GLARE_AREA_RATIO) {
                return Issue.GLARE
            }
            return null
        } finally {
            rgba.release()
            gray.release()
            laplacian.release()
            mean.release()
            deviation.release()
            rgb.release()
            hsv.release()
            glareMask.release()
            if (work !== source) work.recycle()
        }
    }
}
