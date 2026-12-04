package com.example.pocketscan.core.export

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import java.io.File

/** 给导出的 PDF 加用户密码（AES/RC4 128 位，由 PDFBox 生成标准加密字典）。 */
object PdfEncryptor {

    fun encrypt(context: Context, source: File, password: String): File {
        PDFBoxResourceLoader.init(context.applicationContext)
        val output = File(
            source.parentFile ?: context.cacheDir,
            "${source.nameWithoutExtension}_encrypted.pdf"
        )
        PDDocument.load(source).use { document ->
            val permission = AccessPermission()
            val policy = StandardProtectionPolicy(
                "$password#owner",
                password,
                permission
            ).apply {
                encryptionKeyLength = 128
            }
            document.protect(policy)
            document.save(output)
        }
        return output
    }
}
