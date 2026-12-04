package com.example.pocketscan.core.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

class ImageStore(private val context: Context) {

    private val pagesDir: File
        get() = File(context.filesDir, "pages").apply { mkdirs() }

    fun savePage(bitmap: Bitmap): String {
        // JPEG 不支持透明通道，透明像素会被压成黑色；先统一铺白底，
        // 避免透视裁剪/曲线矫正留下的透明边被保存成黑边或黑弧。
        val opaque = if (bitmap.hasAlpha()) {
            Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888).also {
                val canvas = Canvas(it)
                canvas.drawColor(Color.WHITE)
                canvas.drawBitmap(bitmap, 0f, 0f, null)
            }
        } else {
            bitmap
        }
        try {
            val file = File(pagesDir, "page_${UUID.randomUUID()}.jpg")
            val quality = qualityFor(bitmap.width.toLong() * bitmap.height.toLong())
            FileOutputStream(file).use { out ->
                opaque.compress(Bitmap.CompressFormat.JPEG, quality, out)
            }
            return file.absolutePath
        } finally {
            if (opaque !== bitmap) opaque.recycle()
        }
    }

    /**
     * 按像素总量选 JPEG 质量。
     *
     * 文档扫描全是文字，适度压缩对可读性影响很小，但 PDF 体积能降一半以上。
     * 分档参考扫描全能王的策略（那边默认 60~70），这里留一点余量。
     */
    private fun qualityFor(pixels: Long): Int = when {
        pixels <= 2_000_000L -> 75
        pixels <= 8_000_000L -> 65
        else -> 60
    }

    fun loadPage(path: String): Bitmap? =
        BitmapFactory.decodeFile(path)

    fun deletePage(path: String) {
        runCatching { File(path).delete() }
    }
}
