package com.example.pocketscan

import android.app.Application
import androidx.room.Room
import com.example.pocketscan.core.data.AppDatabase
import com.example.pocketscan.core.data.DocumentRepository
import com.example.pocketscan.core.data.ImageStore

class PocketScanApp : Application() {

    lateinit var repository: DocumentRepository
        private set
    lateinit var database: AppDatabase
        private set

    override fun onCreate() {
        super.onCreate()
        val db = Room.databaseBuilder(
            applicationContext,
            AppDatabase::class.java,
            "pocketscan.db"
        ).addMigrations(
            AppDatabase.MIGRATION_1_2,
            AppDatabase.MIGRATION_2_3,
            AppDatabase.MIGRATION_3_4,
            AppDatabase.MIGRATION_4_5
        ).build()
        database = db
        repository = DocumentRepository(
            dao = db.documentDao(),
            imageStore = ImageStore(applicationContext),
            context = applicationContext
        )
    }
}
