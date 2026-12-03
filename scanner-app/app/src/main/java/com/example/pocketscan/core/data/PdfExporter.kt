package com.example.pocketscan.core.data

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import com.example.pocketscan.core.model.ScanDocument
import java.io.File
import java.io.FileOutputStream
import kotlin.math.min

object PdfExporter {

    private const val PAGE_WIDTH = 1240
    private const val PAGE_HEIGHT = 1754
    private const val MARGIN = 48f

    fun export(context: Context, document: ScanDocument): File {
        require(document.pages.isNotEmpty()) { "文档还没有页面" }

        val pdf = PdfDocument()
        try {
            document.pages.sortedBy { it.orderIndex }.forEachIndexed { index, page ->
                val bitmap = BitmapFactory.decodeFile(page.imagePath) ?: return@forEachIndexed
                val pageInfo = PdfDocument.PageInfo.Builder(
                    PAGE_WIDTH,
                    PAGE_HEIGHT,
                    index + 1
                ).create()
                val pdfPage = pdf.startPage(pageInfo)
                val canvas = pdfPage.canvas
                canvas.drawColor(Color.WHITE)

                val availableWidth = PAGE_WIDTH - MARGIN * 2
                val availableHeight = PAGE_HEIGHT - MARGIN * 2
                val scale = min(
                    availableWidth / bitmap.width.toFloat(),
                    availableHeight / bitmap.height.toFloat()
                )
                val dx = (PAGE_WIDTH - bitmap.width * scale) / 2f
                val dy = (PAGE_HEIGHT - bitmap.height * scale) / 2f
                val matrix = Matrix().apply {
                    postScale(scale, scale)
                    postTranslate(dx, dy)
                }
                canvas.drawBitmap(bitmap, matrix, Paint(Paint.ANTI_ALIAS_FLAG))
                pdf.finishPage(pdfPage)
                bitmap.recycle()
            }

            val outDir = File(context.cacheDir, "exports").apply { mkdirs() }
            val safeTitle = document.title
                .replace(Regex("[\\\\/:*?\"<>|]"), "_")
                .ifBlank { "PocketScan" }
            val outFile = File(outDir, "${safeTitle}_${System.currentTimeMillis()}.pdf")
            FileOutputStream(outFile).use { pdf.writeTo(it) }
            return outFile
        } finally {
            pdf.close()
        }
    }
}
