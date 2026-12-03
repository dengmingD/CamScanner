package com.example.pocketscan.core.imaging

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min

/**
 * 双页拆分：在图片中部找书脊暗谷，按竖直中线切成左右两页。
 *
 * 扫描全能王用 native 的 PageScanner.ScanImgPNew 做四边形检测；
 * 这里用列方向暗度投影做轻量近似，适合书脊明显、拍摄较正的场景。
 */
object DoublePageSplitter {

    private const val TARGET_WIDTH = 480
    private const val MIN_SPINE_GAIN = 10f

    /** 返回 1 张（未检测到双页）或 2 张（左、右半页）。不会回收入参。 */
    fun split(source: Bitmap): List<Bitmap> {
        val spine = detectSpine(source) ?: return listOf(source)
        val left = Bitmap.createBitmap(source, 0, 0, spine, source.height)
        val right = Bitmap.createBitmap(source, spine, 0, source.width - spine, source.height)
        return listOf(left, right)
    }

    /** 返回书脊在原始图片中的 x 坐标；未检测到返回 null。 */
    fun detectSpine(source: Bitmap): Int? {
        if (source.width < 200 || source.height < 200) return null
        val scale = min(1f, TARGET_WIDTH.toFloat() / source.width)
        val width = max(1, (source.width * scale).toInt())
        val height = max(1, (source.height * scale).toInt())
        val scaled = if (width == source.width && height == source.height) {
            source
        } else {
            Bitmap.createScaledBitmap(source, width, height, true)
        }
        val pixels = IntArray(width * height)
        scaled.getPixels(pixels, 0, width, 0, 0, width, height)
        if (scaled !== source) scaled.recycle()

        val startY = (height * 0.12f).toInt()
        val endY = (height * 0.88f).toInt().coerceAtMost(height)
        if (endY - startY < 20) return null

        // 每列平均暗度（255 - 灰度）
        val darkness = FloatArray(width)
        for (x in 0 until width) {
            var sum = 0L
            for (y in startY until endY) {
                val color = pixels[y * width + x]
                val gray = ((color shr 16 and 0xFF) * 299 +
                    (color shr 8 and 0xFF) * 587 +
                    (color and 0xFF) * 114) / 1000
                sum += 255 - gray
            }
            darkness[x] = sum.toFloat() / (endY - startY)
        }

        // 水平平滑，避免单列噪声
        val radius = max(2, width / 120)
        val smooth = FloatArray(width)
        for (x in 0 until width) {
            var sum = 0f
            var count = 0
            for (dx in -radius..radius) {
                val nx = x + dx
                if (nx in 0 until width) {
                    sum += darkness[nx]
                    count++
                }
            }
            smooth[x] = sum / count
        }

        val leftBound = (width * 0.25f).toInt()
        val rightBound = (width * 0.75f).toInt()
        if (rightBound - leftBound < 10) return null

        val central = smooth.copyOfRange(leftBound, rightBound).sortedArray()
        val median = central[central.size / 2]

        var peakIndex = leftBound
        var peak = smooth[leftBound]
        for (x in leftBound until rightBound) {
            if (smooth[x] > peak) {
                peak = smooth[x]
                peakIndex = x
            }
        }
        if (peak - median < MIN_SPINE_GAIN) return null

        // 峰值必须是局部极大，避免把整块暗区当书脊
        for (dx in -3..3) {
            if (dx == 0) continue
            val nx = peakIndex + dx
            if (nx in 0 until width && smooth[nx] >= peak) return null
        }

        // 书脊应明显暗于左右两侧
        var sideSum = 0f
        var sideCount = 0
        for (x in 0 until leftBound) {
            sideSum += smooth[x]
            sideCount++
        }
        for (x in rightBound until width) {
            sideSum += smooth[x]
            sideCount++
        }
        val sideAverage = if (sideCount > 0) sideSum / sideCount else 0f
        if (peak - sideAverage < MIN_SPINE_GAIN * 0.6f) return null

        return (peakIndex / scale).toInt().coerceIn(4, source.width - 4)
    }
}
