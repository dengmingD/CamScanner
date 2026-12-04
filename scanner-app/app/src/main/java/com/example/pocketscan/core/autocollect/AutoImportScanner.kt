package com.example.pocketscan.core.autocollect

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import com.example.pocketscan.core.data.DocumentRepository
import com.example.pocketscan.core.pdf.PdfImporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class AutoImportCandidate(
    val uri: Uri,
    val name: String,
    val mimeType: String,
    val size: Long,
    val isPdf: Boolean
) {
    /** 同一 URI + 大小 + 文件名视为同一文件，用于跳过已收录项。 */
    val dedupeKey: String get() = "$uri|$size|$name"
}

/**
 * 本机文档收录的简化实现：
 * 用户多选 PDF / 图片，按记录跳过已收录文件，再逐个导入为独立文档。
 */
object AutoImportScanner {

    private const val PREFS = "auto_import"
    private const val KEY_DONE_KEYS = "done_keys"

    private const val MIME_PDF = "application/pdf"
    private const val MAX_IMAGE_EDGE = 3000

    fun loadDoneKeys(context: Context): Set<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_DONE_KEYS, emptySet())
            ?.toSet()
            .orEmpty()

    fun markDone(context: Context, keys: Collection<String>) {
        if (keys.isEmpty()) return
        val merged = loadDoneKeys(context).toMutableSet().apply { addAll(keys) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_DONE_KEYS, merged)
            .apply()
    }

    suspend fun resolve(context: Context, uris: List<Uri>): List<AutoImportCandidate> =
        withContext(Dispatchers.IO) {
            uris.mapNotNull { uri -> resolveOne(context, uri) }
        }

    private fun resolveOne(context: Context, uri: Uri): AutoImportCandidate? {
        val mimeType = context.contentResolver.getType(uri).orEmpty()
        var name = ""
        var size = 0L
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    name = cursor.getString(0).orEmpty()
                    size = cursor.getLong(1)
                }
            }
        }
        if (name.isBlank()) {
            name = uri.lastPathSegment?.substringAfterLast('/').orEmpty().ifBlank { "未命名文件" }
        }
        val isPdf = mimeType == MIME_PDF || name.endsWith(".pdf", ignoreCase = true)
        val isImage = mimeType.startsWith("image/") ||
            name.substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg", "png", "webp")
        if (!isPdf && !isImage) return null
        return AutoImportCandidate(
            uri = uri,
            name = name,
            mimeType = mimeType,
            size = size,
            isPdf = isPdf
        )
    }

    /** 导入单个文件；PDF 走现有 PdfImporter，图片创建单页文档。 */
    suspend fun import(
        context: Context,
        repository: DocumentRepository,
        candidate: AutoImportCandidate
    ): Boolean = withContext(Dispatchers.IO) {
        if (candidate.isPdf) {
            val result = PdfImporter.importPdf(context, repository, candidate.uri)
            result.imported > 0
        } else {
            val bitmap = decodeSampled(context, candidate.uri) ?: return@withContext false
            try {
                val title = candidate.name.substringBeforeLast('.')
                    .ifBlank { candidate.name }
                val documentId = repository.createDocument(title)
                repository.addPage(documentId, bitmap)
                true
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }
    }

    private fun decodeSampled(context: Context, uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sampleSize > MAX_IMAGE_EDGE) {
            sampleSize *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        }
    }
}
