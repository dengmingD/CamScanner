package com.example.pocketscan.core.export

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.core.content.FileProvider
import com.example.pocketscan.core.imaging.LongImageStitcher
import java.io.File
import java.io.FileOutputStream

/** 把多页图片拼成一张长图并导出为 JPG。 */
object LongImageExporter {

    fun export(context: Context, documentTitle: String, bitmaps: List<Bitmap>): File {
        require(bitmaps.isNotEmpty()) { "没有可导出的页面" }
        val stitched = LongImageStitcher.stitch(bitmaps)
        try {
            val dir = File(context.cacheDir, "exports").apply { mkdirs() }
            val safeTitle = documentTitle
                .replace(Regex("[\\\\/:*?\"<>|]"), "_")
                .ifBlank { "PocketScan" }
            val file = File(dir, "${safeTitle}_长图_${System.currentTimeMillis()}.jpg")
            FileOutputStream(file).use { out ->
                stitched.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }
            return file
        } finally {
            stitched.recycle()
        }
    }

    fun share(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "分享长图"))
    }
}
