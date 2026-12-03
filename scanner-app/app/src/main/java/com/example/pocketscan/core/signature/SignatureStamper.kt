package com.example.pocketscan.core.signature

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF

/**
 * 签名合成：把手写签名贴到页面右下角。
 *
 * 对应扫描全能王"签名"功能的最小实现：
 * 签名是透明底 PNG，按页面宽度比例缩放后盖章。
 */
object SignatureStamper {

    /** 去掉透明边缘，避免盖章时留大片空白。 */
    fun trimTransparent(source: Bitmap): Bitmap {
        val width = source.width
        val height = source.height
        if (width <= 0 || height <= 0) return source
        val pixels = IntArray(width * height)
        source.getPixels(pixels, 0, width, 0, 0, width, height)

        var left = width
        var top = height
        var right = -1
        var bottom = -1
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (pixels[y * width + x] ushr 24 > 8) {
                    if (x < left) left = x
                    if (x > right) right = x
                    if (y < top) top = y
                    if (y > bottom) bottom = y
                }
            }
        }
        if (right < left || bottom < top) return source

        val padding = 4
        val crop = Rect(
            (left - padding).coerceAtLeast(0),
            (top - padding).coerceAtLeast(0),
            (right + padding + 1).coerceAtMost(width),
            (bottom + padding + 1).coerceAtMost(height)
        )
        val trimmed = Bitmap.createBitmap(source, crop.left, crop.top, crop.width(), crop.height())
        if (trimmed !== source) source.recycle()
        return trimmed
    }

    /** 把签名按页面宽度比例贴到右下角，返回新页面。 */
    fun stamp(
        page: Bitmap,
        signature: Bitmap,
        relativeWidth: Float = 0.28f,
        marginRatio: Float = 0.04f
    ): Bitmap {
        val output = page.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(output)
        val targetWidth = page.width * relativeWidth
        val scale = targetWidth / signature.width
        val width = signature.width * scale
        val height = signature.height * scale
        val margin = page.width * marginRatio
        val left = page.width - width - margin
        val top = page.height - height - margin
        canvas.drawBitmap(
            signature,
            null,
            RectF(left, top, left + width, top + height),
            null
        )
        return output
    }
}
