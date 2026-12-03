package com.example.pocketscan.core.export

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream

/** 把页面图逐张导出为 JPG，写入系统相册的 Pictures/PocketScan。 */
object PageImageExporter {

    fun exportToGallery(context: Context, documentTitle: String, bitmaps: List<Bitmap>): Int {
        if (bitmaps.isEmpty()) return 0
        val safeTitle = documentTitle
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .ifBlank { "PocketScan" }
        val stamp = System.currentTimeMillis()
        var exported = 0
        bitmaps.forEachIndexed { index, bitmap ->
            val name = "${safeTitle}_第${index + 1}页_$stamp.jpg"
            val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveWithMediaStore(context, name, bitmap)
            } else {
                saveLegacy(context, name, bitmap)
            }
            if (uri != null) exported++
        }
        return exported
    }

    private fun saveWithMediaStore(context: Context, name: String, bitmap: Bitmap): Uri? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(
                MediaStore.Images.Media.RELATIVE_PATH,
                "${Environment.DIRECTORY_PICTURES}/PocketScan"
            )
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)) {
                    throw IllegalStateException("压缩失败")
                }
            } ?: throw IllegalStateException("无法打开输出流")
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        } catch (error: Exception) {
            resolver.delete(uri, null, null)
            null
        }
    }

    /** Android 9 及以下：写入应用外部目录并通知相册扫描。 */
    private fun saveLegacy(context: Context, name: String, bitmap: Bitmap): Uri? {
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: return null
        val file = File(dir, name)
        return try {
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }
            MediaScannerConnection.scanFile(
                context,
                arrayOf(file.absolutePath),
                arrayOf("image/jpeg"),
                null
            )
            Uri.fromFile(file)
        } catch (error: Exception) {
            null
        }
    }
}
