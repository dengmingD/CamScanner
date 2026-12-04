package com.example.pocketscan.core.model

enum class PageFilter(val label: String) {
    ORIGINAL("原图"),
    MAGIC("魔法增强"),
    WHITEBOARD("白板增强"),
    GRAYSCALE("黑白"),
    DESHADOW("去阴影")
}

data class ScanPage(
    val id: Long,
    val documentId: Long,
    val imagePath: String,
    val orderIndex: Int,
    val filter: PageFilter,
    val ocrText: String = "",
    val deletedAt: Long? = null
)

data class ScanDocument(
    val id: Long,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val pages: List<ScanPage>,
    val tags: List<String> = emptyList()
)

/** 一页票据的要素，pageId 同时作为主键。 */
data class ReceiptInfo(
    val pageId: Long,
    val documentId: Long,
    val date: String = "",
    val merchant: String = "",
    val amount: String = "",
    val currency: String = "",
    val category: String = "",
    val note: String = ""
)
