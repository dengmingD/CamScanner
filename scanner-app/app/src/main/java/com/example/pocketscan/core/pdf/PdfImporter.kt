package com.example.pocketscan.core.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.example.pocketscan.core.data.DocumentRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * PDF 导入：用系统 PdfRenderer 逐页渲染成图片，写入现有文档结构。
 *
 * 对应扫描全能王的 LocalPdfImportProcessor，但只做最小闭环：
 * 非加密 PDF、最多 20 页、144dpi 渲染。
 */
object PdfImporter {

    const val MAX_PAGES = 20

    private const val TAG = "PocketScanPdf"

    private const val RENDER_SCALE = 2.0f

    data class Result(val documentId: Long, val imported: Int, val total: Int)

    suspend fun importPdf(
        context: Context,
        repository: DocumentRepository,
        uri: Uri
    ): Result = withContext(Dispatchers.IO) {
        Log.i(TAG, "start: uri=$uri")
        val resolver = context.contentResolver
        val displayName = queryDisplayName(context, uri)
        Log.i(TAG, "displayName=$displayName")
        val title = displayName?.removeSuffix(".pdf").orEmpty().ifBlank {
            "PDF " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
        }

        val descriptor = resolver.openFileDescriptor(uri, "r") ?: error("无法读取 PDF 文件")
        val renderer = try {
            PdfRenderer(descriptor)
        } catch (error: SecurityException) {
            descriptor.close()
            error("暂不支持加密 PDF")
        } catch (error: Exception) {
            descriptor.close()
            throw error
        }

        try {
            val total = renderer.pageCount
            Log.i(TAG, "pageCount=$total")
            if (total <= 0) error("PDF 没有页面")
            val count = min(total, MAX_PAGES)
            val documentId = repository.createDocument(title)
            Log.i(TAG, "documentId=$documentId, importing=$count")

            for (index in 0 until count) {
                val page = renderer.openPage(index)
                try {
                    val width = (page.width * RENDER_SCALE).roundToInt().coerceAtLeast(1)
                    val height = (page.height * RENDER_SCALE).roundToInt().coerceAtLeast(1)
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    repository.addPage(documentId, bitmap)
                    bitmap.recycle()
                } finally {
                    page.close()
                }
            }
            Result(documentId, count, total)
        } finally {
            renderer.close()
            descriptor.close()
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
    }
}
