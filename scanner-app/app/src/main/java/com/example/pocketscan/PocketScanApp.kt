package com.example.pocketscan

import android.app.Application
import androidx.room.Room
import com.example.pocketscan.core.data.AppDatabase
import com.example.pocketscan.core.data.DocumentRepository
import com.example.pocketscan.core.data.ImageStore

class PocketScanApp : Application() {

    lateinit var repository: DocumentRepository
        private set

    override fun onCreate() {
        super.onCreate()
        val database = Room.databaseBuilder(
            applicationContext,
            AppDatabase::class.java,
            "pocketscan.db"
        ).addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3).build()
        repository = DocumentRepository(
            dao = database.documentDao(),
            imageStore = ImageStore(applicationContext),
            context = applicationContext
        )
    }
}
