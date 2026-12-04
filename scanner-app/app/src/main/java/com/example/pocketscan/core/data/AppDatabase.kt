package com.example.pocketscan.core.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Relation
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Entity(tableName = "documents")
data class DocumentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    /** 逗号分隔的标签，用于首页筛选。 */
    val tags: String = ""
)

@Entity(
    tableName = "pages",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("documentId")]
)
data class PageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val documentId: Long,
    val imagePath: String,
    val orderIndex: Int,
    val filter: String = "ORIGINAL",
    /** OCR 识别结果缓存，图片变更时清空。 */
    val ocrText: String = "",
    /** 软删除时间戳；为空表示正常页面。 */
    val deletedAt: Long? = null
)

data class DocumentWithPages(
    @Embedded val document: DocumentEntity,
    @Relation(parentColumn = "id", entityColumn = "documentId")
    val pages: List<PageEntity>
)

@Entity(
    tableName = "receipts",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("documentId")]
)
data class ReceiptEntity(
    @PrimaryKey val pageId: Long,
    val documentId: Long,
    val date: String = "",
    val merchant: String = "",
    val amount: String = "",
    val currency: String = "",
    val category: String = "",
    val note: String = "",
    val updatedAt: Long = 0
)

@Dao
interface DocumentDao {
    @Transaction
    @Query("SELECT * FROM documents ORDER BY updatedAt DESC")
    fun observeDocuments(): kotlinx.coroutines.flow.Flow<List<DocumentWithPages>>

    @Transaction
    @Query("SELECT * FROM documents WHERE id = :id")
    fun observeDocument(id: Long): kotlinx.coroutines.flow.Flow<DocumentWithPages?>

    @Query("SELECT * FROM documents WHERE id = :id")
    suspend fun getDocument(id: Long): DocumentEntity?

    @Transaction
    @Query("SELECT * FROM documents WHERE id = :id")
    suspend fun getDocumentWithPages(id: Long): DocumentWithPages?

    @Query("SELECT * FROM pages WHERE id = :id")
    suspend fun getPage(id: Long): PageEntity?

    @Query("SELECT COALESCE(MAX(orderIndex), -1) FROM pages WHERE documentId = :documentId")
    suspend fun maxPageOrder(documentId: Long): Int

    @Insert
    suspend fun insertDocument(document: DocumentEntity): Long

    @Insert
    suspend fun insertPage(page: PageEntity): Long

    @Update
    suspend fun updatePage(page: PageEntity)

    @Delete
    suspend fun deletePage(page: PageEntity)

    @Query("DELETE FROM documents WHERE id = :id")
    suspend fun deleteDocument(id: Long)

    @Query("UPDATE documents SET title = :title, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateDocument(id: Long, title: String, updatedAt: Long)

    @Query("UPDATE documents SET tags = :tags, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateDocumentTags(id: Long, tags: String, updatedAt: Long)

    @Query("UPDATE documents SET updatedAt = :updatedAt WHERE id = :id")
    suspend fun touchDocument(id: Long, updatedAt: Long)

    @Query("UPDATE pages SET orderIndex = orderIndex + 1 WHERE documentId = :documentId AND orderIndex > :orderIndex")
    suspend fun shiftPageOrders(documentId: Long, orderIndex: Int)

    @Query("UPDATE pages SET orderIndex = :orderIndex WHERE id = :pageId")
    suspend fun updatePageOrder(pageId: Long, orderIndex: Int)

    @Query("UPDATE pages SET deletedAt = :timestamp WHERE id = :pageId")
    suspend fun markPageDeleted(pageId: Long, timestamp: Long)

    @Query("UPDATE pages SET deletedAt = NULL WHERE id = :pageId")
    suspend fun restorePage(pageId: Long)

    @Query("SELECT * FROM pages WHERE documentId = :documentId AND deletedAt IS NOT NULL ORDER BY deletedAt DESC")
    suspend fun getDeletedPages(documentId: Long): List<PageEntity>

    @Query("DELETE FROM pages WHERE id = :pageId")
    suspend fun purgePage(pageId: Long)

    @Query("SELECT * FROM receipts WHERE documentId = :documentId ORDER BY pageId")
    suspend fun getReceipts(documentId: Long): List<ReceiptEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReceipt(receipt: ReceiptEntity)

    @Query("DELETE FROM receipts WHERE pageId = :pageId")
    suspend fun deleteReceipt(pageId: Long)
}

@Database(
    entities = [DocumentEntity::class, PageEntity::class, ReceiptEntity::class],
    version = 5,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun documentDao(): DocumentDao

    companion object {
        /** v1 → v2：页面表新增 OCR 文本缓存列。 */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE pages ADD COLUMN ocrText TEXT NOT NULL DEFAULT ''")
            }
        }

        /** v2 → v3：新增票据要素表，随文档级联删除。 */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `receipts` (
                        `pageId` INTEGER NOT NULL,
                        `documentId` INTEGER NOT NULL,
                        `date` TEXT NOT NULL,
                        `merchant` TEXT NOT NULL,
                        `amount` TEXT NOT NULL,
                        `currency` TEXT NOT NULL,
                        `category` TEXT NOT NULL,
                        `note` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`pageId`),
                        FOREIGN KEY(`documentId`) REFERENCES `documents`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_receipts_documentId` ON `receipts` (`documentId`)"
                )
            }
        }

        /** v3 → v4：页面表新增软删除时间列，支持最近删除。 */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE pages ADD COLUMN deletedAt INTEGER")
            }
        }

        /** v4 → v5：文档表新增标签列。 */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE documents ADD COLUMN tags TEXT NOT NULL DEFAULT ''")
            }
        }
    }
}
