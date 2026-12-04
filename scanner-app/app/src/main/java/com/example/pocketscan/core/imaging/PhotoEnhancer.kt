package com.example.pocketscan.core.imaging

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.util.Log
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 文档增强滤镜，对应扫描全能王的 ENHANCE_MODE_MAGIC_2(17) 与 ENHANCE_MODE_BLACKWHITE(19)。
 *
 * - [enhanceMagic]：灰世界白平衡 + CLAHE + 轻度锐化，纸面趋白、字迹趋黑且保留颜色。
 * - [binarize]：局部自适应阈值，比全局 Otsu 更适合光照不均的拍摄页。
 */
object PhotoEnhancer {

    private const val TAG = "PocketScanFilter"

    /** 处理前把长边压到这个尺寸，兼顾耗时与效果。 */
    private const val MAX_PROCESS_SIDE = 1600.0

    /** CLAHE 的对比度上限与分块大小。 */
    private const val CLAHE_CLIP = 2.5
    private const val CLAHE_TILE = 8.0

    /** 锐化强度：原图 1.35 + 反高斯 -0.35。 */
    private const val UNSHARP_AMOUNT = 1.35
    private const val UNSHARP_SIGMA = 1.2

    fun enhanceMagic(source: Bitmap): Bitmap = process(source) { rgb ->
        applyGrayWorldWhiteBalance(rgb)
        applyClahe(rgb)
        applyUnsharpMask(rgb)
    }

    /** 对比度（0.5~2.0）与亮度（-60~80）微调，作用于滤镜之后。 */
    fun adjust(source: Bitmap, contrast: Float, brightness: Float): Bitmap {
        if (contrast == 1f && brightness == 0f) return source
        val offset = (1f - contrast) * 128f + brightness
        val matrix = ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, offset,
                0f, contrast, 0f, 0f, offset,
                0f, 0f, contrast, 0f, offset,
                0f, 0f, 0f, 1f, 0f
            )
        )
        val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        Canvas(output).drawBitmap(
            source,
            0f,
            0f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(matrix)
            }
        )
        return output
    }

    /**
     * 白板增强：光照归一化 + 暗底自动反色 + 自适应二值化。
     * 对应扫描全能王的 ENHANCE_PAD(118) / ENHANCE_PAD_BOARD(120) 一类预设。
     */
    fun enhanceWhiteboard(source: Bitmap): Bitmap = process(source) { rgb ->
        val gray = Mat()
        val background = Mat()
        val normalized = Mat()
        val grayFloat = Mat()
        val backgroundFloat = Mat()
        try {
            Imgproc.cvtColor(rgb, gray, Imgproc.COLOR_RGB2GRAY)
            val side = (min(rgb.width(), rgb.height()) / 8).coerceAtLeast(31)
            val kernel = if (side % 2 == 0) side + 1 else side
            Imgproc.GaussianBlur(
                gray,
                background,
                Size(kernel.toDouble(), kernel.toDouble()),
                0.0
            )
            gray.convertTo(grayFloat, CvType.CV_32F)
            background.convertTo(backgroundFloat, CvType.CV_32F)
            Core.add(backgroundFloat, Scalar(8.0), backgroundFloat)
            Core.divide(grayFloat, backgroundFloat, normalized, 255.0)
            normalized.convertTo(normalized, CvType.CV_8UC1)

            // 深色黑板自动反色
            if (Core.mean(normalized).`val`[0] < 110.0) {
                Core.bitwise_not(normalized, normalized)
            }
            Imgproc.medianBlur(normalized, normalized, 3)
            Imgproc.adaptiveThreshold(
                normalized,
                normalized,
                255.0,
                Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                Imgproc.THRESH_BINARY,
                adaptiveBlockSize(normalized),
                10.0
            )
            Imgproc.cvtColor(normalized, rgb, Imgproc.COLOR_GRAY2RGB)
        } finally {
            listOf(gray, background, normalized, grayFloat, backgroundFloat)
                .forEach { it.release() }
        }
    }

    fun binarize(source: Bitmap): Bitmap = process(source) { rgb ->
        val gray = Mat()
        val denoised = Mat()
        try {
            Imgproc.cvtColor(rgb, gray, Imgproc.COLOR_RGB2GRAY)
            Imgproc.medianBlur(gray, denoised, 3)
            val block = adaptiveBlockSize(denoised)
            Imgproc.adaptiveThreshold(
                denoised,
                gray,
                255.0,
                Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                Imgproc.THRESH_BINARY,
                block,
                12.0
            )
            Imgproc.cvtColor(gray, rgb, Imgproc.COLOR_GRAY2RGB)
        } finally {
            gray.release()
            denoised.release()
        }
    }

    /** 缩放 → OpenCV 处理 → 还原原始尺寸的统一入口。 */
    private fun process(source: Bitmap, transform: (Mat) -> Unit): Bitmap {
        if (!DocumentEdgeDetector.isAvailable()) {
            Log.w(TAG, "OpenCV 不可用，跳过滤镜")
            return source
        }
        return runCatching {
            val scale = min(1.0, MAX_PROCESS_SIDE / max(source.width, source.height))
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
            try {
                val rgba = Mat()
                val rgb = Mat()
                val outRgba = Mat()
                try {
                    Utils.bitmapToMat(work, rgba)
                    Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
                    transform(rgb)
                    Imgproc.cvtColor(rgb, outRgba, Imgproc.COLOR_RGB2RGBA)
                    val processed = Bitmap.createBitmap(
                        rgb.width(),
                        rgb.height(),
                        Bitmap.Config.ARGB_8888
                    )
                    Utils.matToBitmap(outRgba, processed)
                    if (work === source) {
                        processed
                    } else {
                        val restored = Bitmap.createScaledBitmap(
                            processed,
                            source.width,
                            source.height,
                            true
                        )
                        processed.recycle()
                        restored
                    }
                } finally {
                    listOf(rgba, rgb, outRgba).forEach { it.release() }
                }
            } finally {
                if (work !== source) work.recycle()
            }
        }.getOrElse { error ->
            Log.w(TAG, "滤镜处理失败: ${error.message}")
            source
        }
    }

    /** 灰世界白平衡：按各通道均值把比例拉平，偏色纸面会回到中性。 */
    private fun applyGrayWorldWhiteBalance(rgb: Mat) {
        val mean = Core.mean(rgb)
        val average = (mean.`val`[0] + mean.`val`[1] + mean.`val`[2]) / 3.0
        val channels = ArrayList<Mat>(3)
        Core.split(rgb, channels)
        try {
            for (i in 0..2) {
                val gain = (average / max(mean.`val`[i], 1.0)).coerceIn(0.7, 1.4)
                val adjusted = Mat()
                channels[i].convertTo(adjusted, -1, gain, 0.0)
                channels[i].release()
                channels[i] = adjusted
            }
            Core.merge(channels, rgb)
        } finally {
            channels.forEach { it.release() }
        }
    }

    /** 在 LAB 的亮度通道上做 CLAHE，提升局部对比而不放大噪声。 */
    private fun applyClahe(rgb: Mat) {
        val lab = Mat()
        val channels = ArrayList<Mat>(3)
        try {
            Imgproc.cvtColor(rgb, lab, Imgproc.COLOR_RGB2Lab)
            Core.split(lab, channels)
            val clahe = Imgproc.createCLAHE(CLAHE_CLIP, Size(CLAHE_TILE, CLAHE_TILE))
            val equalized = Mat()
            clahe.apply(channels[0], equalized)
            channels[0].release()
            channels[0] = equalized
            Core.merge(channels, lab)
            Imgproc.cvtColor(lab, rgb, Imgproc.COLOR_Lab2RGB)
        } finally {
            channels.forEach { it.release() }
            lab.release()
        }
    }

    /** 反锐化掩模，让文字边缘更清晰。 */
    private fun applyUnsharpMask(rgb: Mat) {
        val blurred = Mat()
        try {
            Imgproc.GaussianBlur(rgb, blurred, Size(0.0, 0.0), UNSHARP_SIGMA)
            Core.addWeighted(rgb, UNSHARP_AMOUNT, blurred, 1.0 - UNSHARP_AMOUNT, 0.0, rgb)
        } finally {
            blurred.release()
        }
    }

    /** 自适应阈值块大小必须是奇数，且小于图像短边。 */
    private fun adaptiveBlockSize(gray: Mat): Int {
        val minSide = min(gray.width(), gray.height())
        var block = 51
        while (block >= minSide && block > 3) {
            block -= 2
        }
        return if (block % 2 == 0) block - 1 else block
    }
}
