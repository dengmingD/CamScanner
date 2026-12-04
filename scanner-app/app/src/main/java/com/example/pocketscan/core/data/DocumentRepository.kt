package com.example.pocketscan.core.data

import android.content.Context
import android.graphics.Bitmap
import com.example.pocketscan.core.imaging.DoublePageSplitter
import com.example.pocketscan.core.imaging.OrientationCorrector
import com.example.pocketscan.core.model.PageFilter
import com.example.pocketscan.core.model.ReceiptInfo
import com.example.pocketscan.core.model.ScanDocument
import com.example.pocketscan.core.model.ScanPage
import com.example.pocketscan.core.receipt.ReceiptCsvExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File

class DocumentRepository(
    private val dao: DocumentDao,
    private val imageStore: ImageStore,
    private val context: Context
) {

    fun observeDocuments(): Flow<List<ScanDocument>> =
        dao.observeDocuments().map { list -> list.map { it.toModel() } }

    fun observeDocument(id: Long): Flow<ScanDocument?> =
        dao.observeDocument(id).map { it?.toModel() }

    suspend fun createDocument(title: String): Long = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        dao.insertDocument(
            DocumentEntity(
                title = title,
                createdAt = now,
                updatedAt = now
            )
        )
    }

    suspend fun addPage(
        documentId: Long,
        bitmap: Bitmap,
        filter: PageFilter = PageFilter.ORIGINAL
    ): Long = withContext(Dispatchers.IO) {
        val path = imageStore.savePage(bitmap)
        val order = dao.maxPageOrder(documentId) + 1
        val pageId = dao.insertPage(
            PageEntity(
                documentId = documentId,
                imagePath = path,
                orderIndex = order,
                filter = filter.name
            )
        )
        dao.touchDocument(documentId, System.currentTimeMillis())
        pageId
    }

    suspend fun getPage(pageId: Long): ScanPage? = withContext(Dispatchers.IO) {
        dao.getPage(pageId)?.toModel()
    }

    /** 在指定顺序之后插入一页，后续页面顺延。 */
    suspend fun addPageAfter(
        documentId: Long,
        afterOrder: Int,
        bitmap: Bitmap,
        filter: PageFilter
    ): Long = withContext(Dispatchers.IO) {
        val path = imageStore.savePage(bitmap)
        dao.shiftPageOrders(documentId, afterOrder)
        val pageId = dao.insertPage(
            PageEntity(
                documentId = documentId,
                imagePath = path,
                orderIndex = afterOrder + 1,
                filter = filter.name
            )
        )
        dao.touchDocument(documentId, System.currentTimeMillis())
        pageId
    }

    /** 对文档内所有页面尝试双页拆分，返回成功拆分的页数。 */
    suspend fun splitDoublePages(documentId: Long): Int = withContext(Dispatchers.IO) {
        val document = dao.getDocumentWithPages(documentId)?.toModel() ?: return@withContext 0
        var inserted = 0
        var offset = 0
        for (page in document.pages.sortedBy { it.orderIndex }) {
            val bitmap = imageStore.loadPage(page.imagePath) ?: continue
            try {
                val halves = DoublePageSplitter.split(bitmap)
                if (halves.size == 2) {
                    val left = halves[0]
                    val right = halves[1]
                    try {
                        updatePageBitmap(page.id, left, page.filter)
                        addPageAfter(documentId, page.orderIndex + offset, right, page.filter)
                        offset++
                        inserted++
                    } finally {
                        if (left !== bitmap && !left.isRecycled) left.recycle()
                        if (right !== bitmap && !right.isRecycled) right.recycle()
                    }
                } else if (halves.size == 1 && halves[0] !== bitmap) {
                    halves[0].recycle()
                }
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }
        inserted
    }

    suspend fun loadPageBitmap(pageId: Long): Bitmap? = withContext(Dispatchers.IO) {
        val page = dao.getPage(pageId) ?: return@withContext null
        imageStore.loadPage(page.imagePath)
    }

    suspend fun updatePageBitmap(
        pageId: Long,
        bitmap: Bitmap,
        filter: PageFilter
    ): Unit = withContext(Dispatchers.IO) {
        val page = dao.getPage(pageId) ?: return@withContext
        val oldPath = page.imagePath
        val newPath = imageStore.savePage(bitmap)
        dao.updatePage(page.copy(imagePath = newPath, filter = filter.name, ocrText = ""))
        dao.deleteReceipt(pageId)
        dao.touchDocument(page.documentId, System.currentTimeMillis())
        imageStore.deletePage(oldPath)
    }

    suspend fun updatePageFilter(pageId: Long, filter: PageFilter): Unit = withContext(Dispatchers.IO) {
        val page = dao.getPage(pageId) ?: return@withContext
        dao.updatePage(page.copy(filter = filter.name))
        dao.touchDocument(page.documentId, System.currentTimeMillis())
    }

    /** 保存 OCR 结果，避免重复识别。 */
    suspend fun updatePageOcr(pageId: Long, text: String): Unit = withContext(Dispatchers.IO) {
        val page = dao.getPage(pageId) ?: return@withContext
        dao.updatePage(page.copy(ocrText = text))
    }

    /** 按 OCR 内容更新文档标题。 */
    suspend fun updateDocumentTitle(documentId: Long, title: String): Unit =
        withContext(Dispatchers.IO) {
            dao.updateDocument(documentId, title, System.currentTimeMillis())
        }

    /** 更新文档标签（逗号分隔）。 */
    suspend fun updateDocumentTags(documentId: Long, tags: String): Unit =
        withContext(Dispatchers.IO) {
            dao.updateDocumentTags(documentId, tags, System.currentTimeMillis())
        }

    suspend fun deletePage(pageId: Long): Unit = withContext(Dispatchers.IO) {
        val page = dao.getPage(pageId) ?: return@withContext
        // 软删除：保留页面文件，进入回收站
        dao.markPageDeleted(pageId, System.currentTimeMillis())
        compactPageOrders(page.documentId)
        dao.touchDocument(page.documentId, System.currentTimeMillis())
    }

    /** 批量删除页面（软删除），返回实际删除数量。 */
    suspend fun deletePages(pageIds: Collection<Long>): Int = withContext(Dispatchers.IO) {
        var deleted = 0
        var documentId: Long? = null
        val now = System.currentTimeMillis()
        for (pageId in pageIds) {
            val page = dao.getPage(pageId) ?: continue
            if (page.deletedAt != null) continue
            documentId = page.documentId
            dao.markPageDeleted(pageId, now)
            deleted++
        }
        documentId?.let { id ->
            compactPageOrders(id)
            dao.touchDocument(id, System.currentTimeMillis())
        }
        deleted
    }

    /** 最近删除的页面。 */
    suspend fun getDeletedPages(documentId: Long): List<ScanPage> =
        withContext(Dispatchers.IO) {
            dao.getDeletedPages(documentId).map { it.toModel() }
        }

    /** 从回收站恢复页面，追加到文档末尾。 */
    suspend fun restorePages(pageIds: Collection<Long>): Int = withContext(Dispatchers.IO) {
        var restored = 0
        var documentId: Long? = null
        for (pageId in pageIds) {
            val page = dao.getPage(pageId) ?: continue
            if (page.deletedAt == null) continue
            documentId = page.documentId
            dao.restorePage(pageId)
            val nextOrder = dao.maxPageOrder(page.documentId) + 1
            dao.updatePageOrder(pageId, nextOrder)
            restored++
        }
        documentId?.let { dao.touchDocument(it, System.currentTimeMillis()) }
        restored
    }

    /** 彻底删除页面（数据库行 + 图片文件）。 */
    suspend fun purgePages(pageIds: Collection<Long>): Int = withContext(Dispatchers.IO) {
        var purged = 0
        var documentId: Long? = null
        for (pageId in pageIds) {
            val page = dao.getPage(pageId) ?: continue
            documentId = page.documentId
            dao.purgePage(pageId)
            dao.deleteReceipt(pageId)
            imageStore.deletePage(page.imagePath)
            purged++
        }
        documentId?.let { dao.touchDocument(it, System.currentTimeMillis()) }
        purged
    }

    /** 清空文档回收站。 */
    suspend fun emptyTrash(documentId: Long): Int =
        purgePages(dao.getDeletedPages(documentId).map { it.id })

    /** 把文档内正常页面的 orderIndex 压紧为 0..n-1。 */
    private suspend fun compactPageOrders(documentId: Long) {
        dao.getDocumentWithPages(documentId)?.pages
            ?.filter { it.deletedAt == null }
            ?.sortedBy { it.orderIndex }
            ?.forEachIndexed { index, page ->
                dao.updatePageOrder(page.id, index)
            }
    }

    /** 批量复制页面，副本插入到原页之后，返回实际复制数量。 */
    suspend fun copyPages(pageIds: Collection<Long>): Int = withContext(Dispatchers.IO) {
        var copied = 0
        var documentId: Long? = null
        // 按页面顺序复制，保证多选时副本顺序与原顺序一致
        val ordered = pageIds.mapNotNull { dao.getPage(it) }.sortedBy { it.orderIndex }
        for (page in ordered) {
            documentId = page.documentId
            val bitmap = imageStore.loadPage(page.imagePath) ?: continue
            try {
                val path = imageStore.savePage(bitmap)
                dao.shiftPageOrders(page.documentId, page.orderIndex)
                dao.insertPage(
                    PageEntity(
                        documentId = page.documentId,
                        imagePath = path,
                        orderIndex = page.orderIndex + 1,
                        filter = page.filter
                    )
                )
                copied++
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }
        documentId?.let { dao.touchDocument(it, System.currentTimeMillis()) }
        copied
    }

    /** 按页面 id 顺序重排，必须与文档现有页面集合完全一致。 */
    suspend fun reorderPages(documentId: Long, orderedPageIds: List<Long>): Boolean =
        withContext(Dispatchers.IO) {
            val document = dao.getDocumentWithPages(documentId) ?: return@withContext false
            val existing = document.pages
                .filter { it.deletedAt == null }
                .map { it.id }
                .toSet()
            if (existing.size != orderedPageIds.size || existing != orderedPageIds.toSet()) {
                return@withContext false
            }
            orderedPageIds.forEachIndexed { index, pageId ->
                dao.updatePageOrder(pageId, index)
            }
            dao.touchDocument(documentId, System.currentTimeMillis())
            true
        }

    /** 批量旋转页面，返回实际处理数量。 */
    suspend fun rotatePages(pageIds: Collection<Long>, degrees: Int): Int =
        withContext(Dispatchers.IO) {
            var rotated = 0
            for (pageId in pageIds) {
                val page = dao.getPage(pageId) ?: continue
                val bitmap = imageStore.loadPage(page.imagePath) ?: continue
                try {
                    val result = OrientationCorrector.rotate(bitmap, degrees)
                    try {
                        val filter = runCatching { PageFilter.valueOf(page.filter) }
                            .getOrDefault(PageFilter.ORIGINAL)
                        updatePageBitmap(pageId, result, filter)
                        rotated++
                    } finally {
                        if (result !== bitmap && !result.isRecycled) result.recycle()
                    }
                } finally {
                    if (!bitmap.isRecycled) bitmap.recycle()
                }
            }
            rotated
        }

    suspend fun deleteDocument(documentId: Long): Unit = withContext(Dispatchers.IO) {
        val document = dao.getDocumentWithPages(documentId)
        document?.pages?.forEach { imageStore.deletePage(it.imagePath) }
        dao.deleteDocument(documentId)
    }

    suspend fun exportPdf(documentId: Long): File = withContext(Dispatchers.IO) {
        val document = dao.getDocumentWithPages(documentId)?.toModel()
            ?: error("文档不存在")
        PdfExporter.export(context, document)
    }

    suspend fun getReceipts(documentId: Long): List<ReceiptInfo> = withContext(Dispatchers.IO) {
        dao.getReceipts(documentId).map { it.toModel() }
    }

    suspend fun saveReceipts(receipts: List<ReceiptInfo>): Unit = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        receipts.forEach { info ->
            dao.upsertReceipt(
                ReceiptEntity(
                    pageId = info.pageId,
                    documentId = info.documentId,
                    date = info.date,
                    merchant = info.merchant,
                    amount = info.amount,
                    currency = info.currency,
                    category = info.category,
                    note = info.note,
                    updatedAt = now
                )
            )
        }
    }

    suspend fun exportReceiptsCsv(documentId: Long): File = withContext(Dispatchers.IO) {
        val document = dao.getDocumentWithPages(documentId)?.toModel()
            ?: error("文档不存在")
        val receipts = dao.getReceipts(documentId).map { it.toModel() }
        val pageIndexById = document.pages
            .sortedBy { it.orderIndex }
            .mapIndexed { index, page -> page.id to index + 1 }
            .toMap()
        ReceiptCsvExporter.export(context, document.title, pageIndexById, receipts)
    }

    private fun ReceiptEntity.toModel(): ReceiptInfo = ReceiptInfo(
        pageId = pageId,
        documentId = documentId,
        date = date,
        merchant = merchant,
        amount = amount,
        currency = currency,
        category = category,
        note = note
    )

    private fun DocumentWithPages.toModel(): ScanDocument = ScanDocument(
        id = document.id,
        title = document.title,
        createdAt = document.createdAt,
        updatedAt = document.updatedAt,
        pages = pages
            .filter { it.deletedAt == null }
            .sortedBy { it.orderIndex }
            .map { it.toModel() },
        tags = document.tags
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    )

    private fun PageEntity.toModel(): ScanPage = ScanPage(
        id = id,
        documentId = documentId,
        imagePath = imagePath,
        orderIndex = orderIndex,
        filter = runCatching { PageFilter.valueOf(filter) }.getOrDefault(PageFilter.ORIGINAL),
        ocrText = ocrText,
        deletedAt = deletedAt
    )
}
