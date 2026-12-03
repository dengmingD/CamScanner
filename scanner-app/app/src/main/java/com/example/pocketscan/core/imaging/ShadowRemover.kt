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
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 基于背景光照估计的去阴影。
 *
 * 思路与扫描全能王 MagicEnhancer 的 deshadow 一致：
 * 用大核高斯模糊估计纸面的光照分布，再把原图除以背景光照归一化到 255。
 * 光照均匀的纸面几乎不变，有阴影/暗角的区域被拉平。
 */
object ShadowRemover {

    private const val TAG = "PocketScanShadow"

    /** 处理前把长边压到这个尺寸，兼顾耗时与效果。 */
    private const val MAX_PROCESS_SIDE = 1600.0

    /** 背景估计核的边长 = 图像短边 / 该系数。 */
    private const val KERNEL_DIVISOR = 12

    /** 背景亮度下限，避免除以接近 0 的值。 */
    private const val BACKGROUND_FLOOR = 8.0

    fun removeShadow(source: Bitmap): Bitmap {
        if (!DocumentEdgeDetector.isAvailable()) {
            Log.w(TAG, "OpenCV 不可用，跳过去阴影")
            return source
        }
        return runCatching { doRemove(source) }.getOrElse { error ->
            Log.w(TAG, "去阴影失败: ${error.message}")
            source
        }
    }

    private fun doRemove(source: Bitmap): Bitmap {
        val scale = minOf(1.0, MAX_PROCESS_SIDE / max(source.width, source.height))
        val work = if (scale < 1.0) {
            Bitmap.createScaledBitmap(
                source,
                (source.width * scale).roundToInt().coerceAtLeast(1),
                (source.height * scale).roundToInt().coerceAtLeast(1),
                true
            )
        } else {
            source
        }

        val rgba = Mat()
        val rgb = Mat()
        val gray = Mat()
        val background = Mat()
        val backgroundRgb = Mat()
        val srcFloat = Mat()
        val bgFloat = Mat()
        val outRgba = Mat()
        try {
            Utils.bitmapToMat(work, rgba)
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            Imgproc.cvtColor(rgb, gray, Imgproc.COLOR_RGB2GRAY)

            val side = (minOf(rgb.width(), rgb.height()) / KERNEL_DIVISOR).coerceAtLeast(15)
            val kernel = if (side % 2 == 0) side + 1 else side
            Imgproc.GaussianBlur(gray, background, Size(kernel.toDouble(), kernel.toDouble()), 0.0)

            Imgproc.cvtColor(background, backgroundRgb, Imgproc.COLOR_GRAY2RGB)
            rgb.convertTo(srcFloat, CvType.CV_32FC3)
            backgroundRgb.convertTo(bgFloat, CvType.CV_32FC3)
            Core.add(bgFloat, Scalar(BACKGROUND_FLOOR, BACKGROUND_FLOOR, BACKGROUND_FLOOR), bgFloat)
            Core.divide(srcFloat, bgFloat, srcFloat, 255.0)
            srcFloat.convertTo(srcFloat, CvType.CV_8UC3)

            Imgproc.cvtColor(srcFloat, outRgba, Imgproc.COLOR_RGB2RGBA)
            val processed = Bitmap.createBitmap(work.width, work.height, Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(outRgba, processed)

            if (work === source) return processed

            val restored = Bitmap.createScaledBitmap(processed, source.width, source.height, true)
            processed.recycle()
            return restored
        } finally {
            listOf(rgba, rgb, gray, background, backgroundRgb, srcFloat, bgFloat, outRgba)
                .forEach { it.release() }
            if (work !== source) work.recycle()
        }
    }
}
