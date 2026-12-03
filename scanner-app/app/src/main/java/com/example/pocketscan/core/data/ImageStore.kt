package com.example.pocketscan.core.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

class ImageStore(private val context: Context) {

    private val pagesDir: File
        get() = File(context.filesDir, "pages").apply { mkdirs() }

    fun savePage(bitmap: Bitmap): String {
        val file = File(pagesDir, "page_${UUID.randomUUID()}.jpg")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
        }
        return file.absolutePath
    }

    fun loadPage(path: String): Bitmap? =
        BitmapFactory.decodeFile(path)

    fun deletePage(path: String) {
        runCatching { File(path).delete() }
    }
}
