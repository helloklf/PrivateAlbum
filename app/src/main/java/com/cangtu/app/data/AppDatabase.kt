package com.cangtu.app.data

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [PhotoEntity::class, HiddenPhotoEntity::class, CloudBackupEntity::class, PhotoGroupEntity::class, PhotoGroupItemEntity::class],
    version = 20,
    exportSchema = false,
)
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

        /** v11 -> v12：新增中移云盘备份记录表（不清空已有数据） */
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

        /** v12 -> v13：隐藏照片记录增加来源（本机/云端下载）与回收站时间 */
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `hidden_photos` ADD COLUMN `source` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `hidden_photos` ADD COLUMN `trashedAt` INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v13 -> v14：照片表增加混淆图标记（扫描时通过元数据/像素特征识别） */
        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `photos` ADD COLUMN `obfuscated` INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v14 -> v15：隐私相册隐藏记录增加混淆图标记 */
        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `hidden_photos` ADD COLUMN `obfuscated` INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v15 -> v16：新增手动成组表（分组信息 + 照片成员关系） */
        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `photo_groups` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, " +
                        "`coverMediaId` INTEGER, `createdAt` INTEGER NOT NULL)",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `photo_group_items` (" +
                        "`mediaId` INTEGER NOT NULL, `groupId` INTEGER NOT NULL, PRIMARY KEY(`mediaId`))",
                )
            }
        }

        /** v16 -> v17：照片表增加视频标记与视频时长（视频混排展示，不参与图片分类） */
        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `photos` ADD COLUMN `isVideo` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `photos` ADD COLUMN `durationMs` INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v17 -> v18：照片表增加 CLIP 图像特征向量（找相似图片用；历史照片由后台补建索引） */
        val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `photos` ADD COLUMN `embedding` BLOB")
            }
        }

        /** v18 -> v19：照片表增加拍摄地点经纬度（相似图片按拍摄地点匹配用；下次扫描时从媒体库补齐） */
        val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `photos` ADD COLUMN `latitude` REAL")
                db.execSQL("ALTER TABLE `photos` ADD COLUMN `longitude` REAL")
            }
        }

        /** v19 -> v20：照片表增加内容 SHA-256（相册瘦身比对云端副本复用；历史记录在比对时补算并回写） */
        val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `photos` ADD COLUMN `sha256` TEXT")
            }
        }
    }
}
