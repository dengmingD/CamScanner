package com.example.pocketscan.core.imaging

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 双页拆分：在图片中部找书脊（暗谷或亮缝），按竖直中线切成左右两页。
 *
 * 扫描全能王用 native 的 PageScanner.ScanImgPNew 做四边形检测；
 * 这里用列方向明暗投影做轻量近似：
 * - 书脊既可能是书缝阴影（暗谷），也可能是两页白边的亮缝，因此取“与两侧反差最大”的列；
 * - 只在中部 40%~60% 搜索，避免把正文的深色内容当成书脊；
 * - 用上/中/下三段分别复核反差，至少两段成立才接受，减少误切。
 */
object DoublePageSplitter {

    private const val TARGET_WIDTH = 480

    /** 书脊与两侧的平均明暗差下限。 */
    private const val MIN_CONTRAST = 14f

    /** 单段垂直复核的反差下限。 */
    private const val BAND_CONTRAST = 3f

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

        val top = (height * 0.12f).toInt()
        val bottom = (height * 0.88f).toInt().coerceAtMost(height)
        if (bottom - top < 20) return null
        val cuts = intArrayOf(
            top,
            (height * 0.45f).toInt().coerceIn(top, bottom),
            (height * 0.72f).toInt().coerceIn(top, bottom),
            bottom
        )

        fun columnDarkness(y0: Int, y1: Int): FloatArray {
            val result = FloatArray(width)
            if (y1 <= y0) return result
            for (x in 0 until width) {
                var sum = 0L
                for (y in y0 until y1) {
                    val color = pixels[y * width + x]
                    val gray = ((color shr 16 and 0xFF) * 299 +
                        (color shr 8 and 0xFF) * 587 +
                        (color and 0xFF) * 114) / 1000
                    sum += 255 - gray
                }
                result[x] = sum.toFloat() / (y1 - y0)
            }
            return result
        }

        val radius = max(2, width / 120)
        fun smoothProfile(profile: FloatArray): FloatArray {
            val smooth = FloatArray(width)
            for (x in 0 until width) {
                var sum = 0f
                var count = 0
                for (dx in -radius..radius) {
                    val nx = x + dx
                    if (nx in 0 until width) {
                        sum += profile[nx]
                        count++
                    }
                }
                smooth[x] = sum / count
            }
            return smooth
        }

        fun mean(array: FloatArray, from: Int, until: Int): Float {
            if (until <= from) return 0f
            var sum = 0f
            for (i in from until until) sum += array[i]
            return sum / (until - from)
        }

        val overall = smoothProfile(columnDarkness(top, bottom))
        val bands = (0 until 3).map { index ->
            smoothProfile(columnDarkness(cuts[index], cuts[index + 1]))
        }

        val leftBound = (width * 0.40f).toInt()
        val rightBound = (width * 0.60f).toInt()
        if (rightBound - leftBound < 6) return null
        val inner = max(3, (width * 0.04f).toInt())
        val outer = max(inner + 3, (width * 0.10f).toInt())

        var bestX = -1
        var bestGain = 0f
        var bestConsistency = 0
        for (x in leftBound until rightBound) {
            val l0 = max(0, x - outer)
            val l1 = max(0, x - inner)
            val r0 = min(width, x + inner)
            val r1 = min(width, x + outer)
            if (l1 <= l0 || r1 <= r0) continue
            val side = (mean(overall, l0, l1) + mean(overall, r0, r1)) / 2f
            val gain = abs(overall[x] - side)
            if (gain > bestGain) {
                var consistency = 0
                bands.forEach { band ->
                    val bandSide = (mean(band, l0, l1) + mean(band, r0, r1)) / 2f
                    if (abs(band[x] - bandSide) > BAND_CONTRAST) consistency++
                }
                bestGain = gain
                bestX = x
                bestConsistency = consistency
            }
        }
        if (bestX < 0 || bestGain < MIN_CONTRAST || bestConsistency < 2) return null
        return (bestX / scale).toInt().coerceIn(4, source.width - 4)
    }
}
