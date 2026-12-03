package com.example.pocketscan.core.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

class ImageStore(private val context: Context) {

    private val pagesDir: File
        get() = File(context.filesDir, "pages").apply { mkdirs() }

    fun savePage(bitmap: Bitmap): String {
        val file = File(pagesDir, "page_${UUID.randomUUID()}.jpg")
        val quality = qualityFor(bitmap.width.toLong() * bitmap.height.toLong())
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
        }
        return file.absolutePath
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
