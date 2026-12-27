package com.cangtu.app

import android.app.Application
import androidx.room.Room
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.cangtu.app.analysis.AnalysisManager
import com.cangtu.app.analysis.PhotoAnalyzer
import com.cangtu.app.data.AppDatabase
import com.cangtu.app.data.ShizukuHelper
import com.cangtu.app.ui.MediaThumbFetcher

class CangTuApp : Application(), ImageLoaderFactory {

    lateinit var database: AppDatabase
        private set
    lateinit var analyzer: PhotoAnalyzer
        private set
    lateinit var analysisManager: AnalysisManager
        private set

    override fun onCreate() {
        super.onCreate()
        // 模型/字段变更时直接重建缓存表（分析结果可重新生成）
        database = Room.databaseBuilder(this, AppDatabase::class.java, "cangtu.db")
            .addMigrations(AppDatabase.MIGRATION_10_11, AppDatabase.MIGRATION_11_12, AppDatabase.MIGRATION_12_13)
            .fallbackToDestructiveMigration()
            .build()
        analyzer = PhotoAnalyzer(this)
        analysisManager = AnalysisManager(this, database.photoDao(), analyzer)
        ShizukuHelper.init(this)
    }

    /** 全局 Coil ImageLoader：注册 MediaStore 缩略图 Fetcher，网格滚动时不再解原图 */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .components { add(MediaThumbFetcher.Factory()) }
        .crossfade(false)
        .build()
}
