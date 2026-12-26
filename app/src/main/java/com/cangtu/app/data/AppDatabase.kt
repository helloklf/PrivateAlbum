package com.cangtu.app.data

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [PhotoEntity::class, HiddenPhotoEntity::class], version = 11, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun photoDao(): PhotoDao

    companion object {
        /** v10 -> v11：新增隐私相册表（不清空已有分析结果） */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `hidden_photos` (" +
                        "`hiddenPath` TEXT NOT NULL, `originalPath` TEXT NOT NULL, `displayName` TEXT NOT NULL, " +
                        "`category` TEXT NOT NULL, `mediaId` INTEGER NOT NULL, `size` INTEGER NOT NULL, " +
                        "`dateModified` INTEGER NOT NULL, `hiddenAt` INTEGER NOT NULL, PRIMARY KEY(`hiddenPath`))",
                )
            }
        }
    }
}
