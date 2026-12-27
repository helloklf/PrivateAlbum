package com.cangtu.app.data

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [PhotoEntity::class, HiddenPhotoEntity::class, CloudBackupEntity::class], version = 12, exportSchema = false)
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

        /** v11 -> v12：新增 139 云盘备份记录表（不清空已有数据） */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `cloud_backups` (" +
                        "`mediaId` INTEGER NOT NULL, `name` TEXT NOT NULL, `size` INTEGER NOT NULL, " +
                        "`sha256` TEXT NOT NULL, `category` TEXT NOT NULL, `remoteFileId` TEXT NOT NULL, " +
                        "`remoteName` TEXT NOT NULL, `backedUpAt` INTEGER NOT NULL, PRIMARY KEY(`mediaId`))",
                )
            }
        }
    }
}
