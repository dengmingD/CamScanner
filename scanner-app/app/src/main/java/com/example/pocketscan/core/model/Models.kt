package com.example.pocketscan.core.model

enum class PageFilter(val label: String) {
    ORIGINAL("原图"),
    MAGIC("魔法增强"),
    WHITEBOARD("白板"),
    GRAYSCALE("黑白"),
    DESHADOW("去阴影")
}

data class ScanPage(
    val id: Long,
    val documentId: Long,
    val imagePath: String,
    val orderIndex: Int,
    val filter: PageFilter,
    val ocrText: String = ""
)

data class ScanDocument(
    val id: Long,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val pages: List<ScanPage>
)
