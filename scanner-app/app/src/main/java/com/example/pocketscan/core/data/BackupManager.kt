package com.example.pocketscan.core.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 本地备份 / 恢复：把数据库三件套与 pages 目录打包成 zip。
 *
 * 备份前先做 WAL checkpoint，避免备份到未合并的写入；
 * 恢复会关闭数据库、替换文件，然后重启进程，让 Room 重新打开新的库。
 */
object BackupManager {

    private val DB_FILES = listOf(
        "pocketscan.db",
        "pocketscan.db-wal",
        "pocketscan.db-shm"
    )

    /** 导出备份，返回打包的页面图片数量。 */
    fun backup(context: Context, database: AppDatabase, uri: Uri): Int {
        runCatching {
            database.openHelper.writableDatabase
                .query("PRAGMA wal_checkpoint(FULL)")
                .close()
        }
        val dbFile = context.getDatabasePath("pocketscan.db")
        val pagesDir = File(context.filesDir, "pages")
        var count = 0
        val raw = context.contentResolver.openOutputStream(uri)
            ?: error("无法写入备份文件")
        ZipOutputStream(BufferedOutputStream(raw)).use { zip ->
            DB_FILES.forEach { name ->
                val file = File(dbFile.parentFile, name)
                if (file.exists()) {
                    zip.putNextEntry(ZipEntry(name))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
            pagesDir.listFiles()?.forEach { file ->
                if (file.isFile) {
                    zip.putNextEntry(ZipEntry("pages/${file.name}"))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                    count++
                }
            }
        }
        return count
    }

    /** 从备份恢复，返回恢复的页面图片数量。调用方随后应 [restart]。 */
    fun restore(context: Context, database: AppDatabase, uri: Uri): Int {
        val temp = File(context.cacheDir, "restore_${System.currentTimeMillis()}")
            .apply { mkdirs() }
        try {
            val raw = context.contentResolver.openInputStream(uri)
                ?: error("无法读取备份文件")
            ZipInputStream(BufferedInputStream(raw)).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val name = entry.name
                    val isDb = name in DB_FILES
                    val isPage = name.startsWith("pages/") && !name.endsWith("/")
                    if (isDb || isPage) {
                        val out = File(temp, name)
                        out.parentFile?.mkdirs()
                        FileOutputStream(out).use { zip.copyTo(it) }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }

            database.close()
            val dbFile = context.getDatabasePath("pocketscan.db")
            DB_FILES.forEach { name ->
                File(dbFile.parentFile, name).takeIf { it.exists() }?.delete()
            }
            val dbDir = dbFile.parentFile
            DB_FILES.forEach { name ->
                val src = File(temp, name)
                if (src.exists()) {
                    dbDir?.mkdirs()
                    src.copyTo(File(dbDir, name), overwrite = true)
                }
            }

            val pagesDir = File(context.filesDir, "pages").apply { mkdirs() }
            pagesDir.listFiles()?.forEach { it.deleteRecursively() }
            var count = 0
            File(temp, "pages").listFiles()?.forEach { file ->
                if (file.isFile) {
                    file.copyTo(File(pagesDir, file.name), overwrite = true)
                    count++
                }
            }
            return count
        } finally {
            temp.deleteRecursively()
        }
    }

    /** 恢复后重启进程，让 Room 使用新的数据库文件。 */
    fun restart(context: Context) {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        context.startActivity(intent)
        Runtime.getRuntime().exit(0)
    }
}
