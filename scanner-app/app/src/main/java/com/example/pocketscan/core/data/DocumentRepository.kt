package com.example.pocketscan.core.data

import android.content.Context
import android.graphics.Bitmap
import com.example.pocketscan.core.imaging.DoublePageSplitter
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

    suspend fun deletePage(pageId: Long): Unit = withContext(Dispatchers.IO) {
        val page = dao.getPage(pageId) ?: return@withContext
        dao.deletePage(page)
        dao.deleteReceipt(pageId)
        imageStore.deletePage(page.imagePath)
        dao.touchDocument(page.documentId, System.currentTimeMillis())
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
        pages = pages.sortedBy { it.orderIndex }.map { it.toModel() }
    )

    private fun PageEntity.toModel(): ScanPage = ScanPage(
        id = id,
        documentId = documentId,
        imagePath = imagePath,
        orderIndex = orderIndex,
        filter = runCatching { PageFilter.valueOf(filter) }.getOrDefault(PageFilter.ORIGINAL),
        ocrText = ocrText
    )
}
