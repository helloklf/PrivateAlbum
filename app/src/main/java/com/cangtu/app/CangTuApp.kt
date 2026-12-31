package com.cangtu.app

import android.app.Application
import androidx.room.Room
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import com.cangtu.app.analysis.AnalysisManager
import com.cangtu.app.data.AppDatabase
import com.cangtu.app.data.ShizukuHelper
import com.cangtu.app.engine.PluginManager
import com.cangtu.app.ui.MediaThumbFetcher
import com.cangtu.app.ui.MediaThumbKeyer
import com.topjohnwu.superuser.Shell
import java.io.File

class CangTuApp : Application(), ImageLoaderFactory {

    lateinit var database: AppDatabase
        private set
    lateinit var pluginManager: PluginManager
        private set
    lateinit var analysisManager: AnalysisManager
        private set

    override fun onCreate() {
        super.onCreate()
        // KernelSU 的 root shell 默认继承 App 自己的挂载命名空间，看不到其它应用的 /data/data 目录
        // （如微信 WebView 缓存）；强制使用全局挂载命名空间（等价 su -M）才能正常读取。
        Shell.setDefaultBuilder(
            Shell.Builder.create().setFlags(Shell.FLAG_MOUNT_MASTER),
        )
        // 模型/字段变更时直接重建缓存表（分析结果可重新生成）
        database = Room.databaseBuilder(this, AppDatabase::class.java, "cangtu.db")
            .addMigrations(
                AppDatabase.MIGRATION_10_11,
                AppDatabase.MIGRATION_11_12,
                AppDatabase.MIGRATION_12_13,
                AppDatabase.MIGRATION_13_14,
                AppDatabase.MIGRATION_14_15,
                AppDatabase.MIGRATION_15_16,
                AppDatabase.MIGRATION_16_17,
                AppDatabase.MIGRATION_17_18,
                AppDatabase.MIGRATION_18_19,
                AppDatabase.MIGRATION_19_20,
            )
            .fallbackToDestructiveMigration()
            .build()
        // 识别引擎、超分等改为可下载插件：先建 PluginManager 异步加载已安装插件，分析任务会等它就绪
        pluginManager = PluginManager(this)
        analysisManager = AnalysisManager(this, database.photoDao(), pluginManager)
        ShizukuHelper.init(this)
    }

    /**
     * 全局 Coil ImageLoader：注册 MediaStore 缩略图 Fetcher，网格滚动时不再解原图。
     *
     * 云端缩略图直链是临时签名、响应头通常不允许缓存，但 fileId 对应的缩略图内容不会变，
     * 所以忽略服务端缓存头，完全按请求里指定的 fileId 磁盘缓存 key 读写，避免每次滚动都重新下载/校验。
     * 磁盘缓存上限比 Coil 默认的 250MB 放宽，让整本云端相册的缩略图都能留在本地。
     */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .components {
            add(MediaThumbFetcher.Factory())
            add(MediaThumbKeyer())
        }
        .respectCacheHeaders(false)
        .diskCache {
            DiskCache.Builder()
                .directory(File(cacheDir, "image_cache"))
                .maxSizePercent(0.03)
                .minimumMaxSizeBytes(64L * 1024 * 1024)
                .maximumMaxSizeBytes(1024L * 1024 * 1024)
                .build()
        }
        .crossfade(false)
        .build()
}
