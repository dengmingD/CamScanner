package com.example.pocketscan.core.receipt

import android.content.Context
import com.example.pocketscan.core.model.ReceiptInfo
import java.io.File
import java.io.FileOutputStream

object ReceiptCsvExporter {

    private val HEADER = listOf("页码", "日期", "商家", "金额", "币种", "分类", "备注")

    /** 导出 CSV，带 UTF-8 BOM，方便 Excel 直接打开不乱码。 */
    fun export(
        context: Context,
        documentTitle: String,
        pageIndexById: Map<Long, Int>,
        receipts: List<ReceiptInfo>
    ): File {
        require(receipts.isNotEmpty()) { "没有可导出的票据" }
        val outDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val safeTitle = documentTitle
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .ifBlank { "PocketScan" }
        val file = File(outDir, "${safeTitle}_票据_${System.currentTimeMillis()}.csv")

        FileOutputStream(file).use { out ->
            out.write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
            val builder = StringBuilder()
            builder.append(HEADER.joinToString(",") { escape(it) }).append("\r\n")
            receipts
                .sortedBy { pageIndexById[it.pageId] ?: Int.MAX_VALUE }
                .forEach { receipt ->
                    val index = pageIndexById[receipt.pageId]
                    val cells = listOf(
                        index?.toString().orEmpty(),
                        receipt.date,
                        receipt.merchant,
                        receipt.amount,
                        receipt.currency,
                        receipt.category,
                        receipt.note
                    )
                    builder.append(cells.joinToString(",") { escape(it) }).append("\r\n")
                }
            out.write(builder.toString().toByteArray(Charsets.UTF_8))
        }
        return file
    }

    private fun escape(value: String): String {
        if (value.isEmpty()) return ""
        val needsQuote = value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        return if (needsQuote) {
            "\"" + value.replace("\"", "\"\"") + "\""
        } else {
            value
        }
    }
}
