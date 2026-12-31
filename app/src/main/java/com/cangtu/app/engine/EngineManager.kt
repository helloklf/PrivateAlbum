package com.cangtu.app.engine

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.SigningInfo
import android.content.res.AssetManager
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.cangtu.app.AppFeatures
import com.cangtu.app.analysis.NoopRecognitionEngine
import com.cangtu.app.analysis.RecognitionEngine
import dalvik.system.DexClassLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/** 识别引擎插件状态（界面用） */
data class EngineState(
    /** 已安装的引擎包版本名；null 表示未安装 */
    val installedVersion: String? = null,
    val busy: Busy = Busy.NONE,
    /** 下载进度 0..1（仅 DOWNLOADING 时有效） */
    val progress: Float = 0f,
    /** 引擎已成功加载（界面据此启用智能分组 / 查找相似等完整功能） */
    val engineActive: Boolean = false,
    val error: String? = null,
) {
    enum class Busy { NONE, DOWNLOADING, INSTALLING, LOADING }
}

/**
 * 识别引擎插件管理器。
 *
 * 引擎包是一个用仓库同一签名打出来的 zip（由 :engine-plugin 构建，内部是 APK 结构：dex/.so/assets，
 * 后缀用 .zip 避免被普通用户误当成 App 安装），内含识别代码、ML Kit / ONNX Runtime 原生库和模型；
 * 宿主把它下载到私有目录后：
 * 1. 校验包名、接口版本与签名（必须与宿主同签名）；
 * 2. 解出 arm64 .so，用 DexClassLoader(带 librarySearchPath) 加载插件 dex；
 * 3. 用反射创建 AssetManager 并 addAssetPath 插件 APK，包装成 Context 供插件读取模型等 assets；
 * 4. 反射调用 com.cangtu.app.analysis.EngineProvider.create(context) 拿到 [RecognitionEngine]。
 *
 * 引擎不是独立 App：不安装、不出现在桌面/应用列表，进程内直接加载；卸载宿主即一并清除。
 */
class EngineManager(context: Context) {

    private val appContext = context.applicationContext
    private val engineRoot = File(appContext.filesDir, "engine")
    private val prefs = appContext.getSharedPreferences("engine_pack", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
    private val installMutex = Mutex()

    private val _state = MutableStateFlow(EngineState())
    val state: StateFlow<EngineState> = _state.asStateFlow()

    /** 引擎安装成功事件（启动时加载已安装插件不会触发），界面据此触发重新分析 */
    val installEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    @Volatile
    private var active: RecognitionEngine = NoopRecognitionEngine()

    /** 启动时加载已有插件的完成信号：分析任务先等它，避免引擎还没加载完就按轻量模式扫完整个相册 */
    private val ready = CompletableDeferred<Unit>()

    private var downloadJob: Job? = null
    @Volatile
    private var downloadCall: Call? = null

    /** 当前生效的识别引擎（未安装插件时为轻量实现） */
    val activeEngine: RecognitionEngine get() = active

    /** 等待启动加载完成并返回当前引擎 */
    suspend fun awaitActive(): RecognitionEngine {
        ready.await()
        return active
    }

    init {
        scope.launch {
            try {
                loadInstalledOnStartup()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "启动加载识别引擎失败", e)
                _state.update {
                    it.copy(busy = EngineState.Busy.NONE, error = "识别引擎加载失败：${e.message ?: e.javaClass.simpleName}")
                }
            } finally {
                ready.complete(Unit)
            }
        }
    }

    private suspend fun loadInstalledOnStartup() {
        val dirName = prefs.getString(KEY_ACTIVE_DIR, null) ?: return
        val dir = File(engineRoot, dirName)
        // 兼容旧版本已安装的 pack.apk；新安装统一用 pack.zip
        val pack = File(dir, "pack.zip").takeIf { it.exists() } ?: File(dir, "pack.apk")
        if (!pack.exists()) {
            prefs.edit().clear().apply()
            return
        }
        val version = prefs.getString(KEY_VERSION, null)
        _state.update { it.copy(installedVersion = version, busy = EngineState.Busy.LOADING) }
        val engine = loadPack(dir, pack)
        active = engine
        withContext(Dispatchers.Main.immediate) { AppFeatures.hasRecognitionEngine = true }
        _state.update { it.copy(busy = EngineState.Busy.NONE, engineActive = true) }
        Log.i(TAG, "启动时已加载识别引擎 v$version")
    }

    /** 从 GitHub Releases 查找引擎包并下载安装；下载/安装进度见 [state] */
    fun downloadAndInstall() {
        if (_state.value.busy != EngineState.Busy.NONE) return
        if (downloadJob?.isActive == true) return
        downloadJob = scope.launch {
            try {
                _state.update { it.copy(busy = EngineState.Busy.DOWNLOADING, progress = 0f, error = null) }
                val url = resolveEngineUrl()
                val tmp = File(engineRoot.apply { mkdirs() }, "download.tmp")
                tmp.delete()
                Log.i(TAG, "开始下载识别引擎包：$url")
                val call = http.newCall(Request.Builder().url(url).header("User-Agent", "CangTu").build())
                downloadCall = call
                call.execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("下载失败：HTTP ${resp.code}")
                    val body = resp.body ?: throw IOException("下载失败：空响应")
                    val total = body.contentLength()
                    body.byteStream().use { input ->
                        tmp.outputStream().use { output ->
                            val buf = ByteArray(64 * 1024)
                            var read = 0L
                            var lastUpdate = 0L
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = input.read(buf)
                                if (n < 0) break
                                output.write(buf, 0, n)
                                read += n
                                val now = SystemClock.elapsedRealtime()
                                if (total > 0 && now - lastUpdate > 120) {
                                    lastUpdate = now
                                    val p = (read.toFloat() / total).coerceIn(0f, 1f)
                                    _state.update { it.copy(progress = p) }
                                }
                            }
                        }
                    }
                }
                currentCoroutineContext().ensureActive()
                installFromApkFile(tmp)
                tmp.delete()
            } catch (e: CancellationException) {
                _state.update { it.copy(busy = EngineState.Busy.NONE, progress = 0f) }
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "下载识别引擎失败", e)
                _state.update {
                    it.copy(busy = EngineState.Busy.NONE, progress = 0f, error = "下载失败：${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    /** 取消正在进行的下载（已开始安装则不可取消） */
    fun cancelDownload() {
        downloadCall?.cancel()
        downloadJob?.cancel()
    }

    /** 从本地文件（如手动推送到设备上的引擎包）导入安装 */
    fun installFromFile(file: File) {
        if (_state.value.busy != EngineState.Busy.NONE) return
        scope.launch {
            try {
                _state.update { it.copy(busy = EngineState.Busy.INSTALLING, progress = 0f, error = null) }
                installFromApkFile(file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "导入识别引擎失败", e)
                _state.update {
                    it.copy(busy = EngineState.Busy.NONE, error = "安装失败：${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    /** 通过系统文件选择器选中的 Uri 导入安装 */
    fun installFromUri(uri: Uri) {
        if (_state.value.busy != EngineState.Busy.NONE) return
        scope.launch {
            try {
                _state.update { it.copy(busy = EngineState.Busy.INSTALLING, progress = 0f, error = null) }
                val tmp = File(engineRoot.apply { mkdirs() }, "import.tmp")
                withContext(Dispatchers.IO) {
                    val input = appContext.contentResolver.openInputStream(uri)
                        ?: throw IOException("无法读取所选文件")
                    input.use { i ->
                        tmp.outputStream().use { o -> i.copyTo(o) }
                    }
                }
                installFromApkFile(tmp)
                tmp.delete()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "导入识别引擎失败", e)
                _state.update {
                    it.copy(busy = EngineState.Busy.NONE, error = "安装失败：${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    /** 移除已安装的引擎，回到轻量扫描模式（已有分析结果保留） */
    fun uninstall() {
        scope.launch {
            installMutex.withLock {
                withContext(Dispatchers.IO) {
                    val old = active
                    active = NoopRecognitionEngine()
                    if (old !is NoopRecognitionEngine) runCatching { old.close() }
                    prefs.edit().clear().apply()
                    engineRoot.listFiles()?.forEach { it.deleteRecursively() }
                    withContext(Dispatchers.Main.immediate) { AppFeatures.hasRecognitionEngine = false }
                    _state.value = EngineState()
                    Log.i(TAG, "已移除识别引擎")
                }
            }
        }
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    // ---------------- 安装 / 加载 ----------------

    private suspend fun installFromApkFile(src: File) = installMutex.withLock {
        withContext(Dispatchers.IO) {
            _state.update { it.copy(busy = EngineState.Busy.INSTALLING, progress = 0f, error = null) }
            try {
                val info = verifyPack(src)
                val dir = File(engineRoot, "v${info.versionCode}-${System.currentTimeMillis()}").apply {
                    deleteRecursively()
                    mkdirs()
                }
                val pack = File(dir, "pack.zip")
                src.copyTo(pack, overwrite = true)
                pack.setReadOnly()
                val libDir = File(dir, "lib").apply { mkdirs() }
                extractNativeLibs(pack, libDir)

                _state.update { it.copy(busy = EngineState.Busy.LOADING) }
                val engine = loadPack(dir, pack)

                val old = active
                active = engine
                if (old !is NoopRecognitionEngine) runCatching { old.close() }
                prefs.edit()
                    .putString(KEY_ACTIVE_DIR, dir.name)
                    .putString(KEY_VERSION, info.versionName)
                    .putLong(KEY_VERSION_CODE, info.versionCode)
                    .apply()
                // 清理旧版本插件目录
                engineRoot.listFiles()?.forEach { f -> if (f != dir) f.deleteRecursively() }
                withContext(Dispatchers.Main.immediate) { AppFeatures.hasRecognitionEngine = true }
                _state.value = EngineState(
                    installedVersion = info.versionName,
                    busy = EngineState.Busy.NONE,
                    engineActive = true,
                )
                Log.i(TAG, "识别引擎安装成功：v${info.versionName} (${info.versionCode})，接口 v${info.apiVersion}")
                installEvents.tryEmit(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "识别引擎安装失败", e)
                _state.update {
                    // 保留旧引擎状态（若原本已安装且仍在运行），只更新错误信息
                    val stillActive = active !is NoopRecognitionEngine
                    it.copy(
                        busy = EngineState.Busy.NONE,
                        progress = 0f,
                        engineActive = stillActive,
                        error = "安装失败：${e.message ?: e.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    /** 校验引擎包的包名、接口版本与签名，不通过直接抛异常 */
    private fun verifyPack(apk: File): PackInfo {
        if (!apk.isFile || apk.length() < 1024 * 1024L) throw IllegalArgumentException("引擎包文件不完整")
        val pm = appContext.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_META_DATA
        val info: PackageInfo = pm.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: throw IllegalArgumentException("引擎包格式无效")
        if (info.packageName != ENGINE_PACKAGE) {
            throw IllegalArgumentException("不是藏图的识别引擎包")
        }
        val api = info.applicationInfo?.metaData?.getInt(KEY_ENGINE_API, 0) ?: 0
        if (api != ENGINE_API_VERSION) {
            throw IllegalArgumentException("引擎包版本不兼容（需要接口 v$ENGINE_API_VERSION，实际 v$api）")
        }
        val appDigests = runCatching {
            certDigests(pm.getPackageInfo(appContext.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo)
        }.getOrDefault(emptySet())
        val packDigests = certDigests(info.signingInfo)
        if (appDigests.isEmpty() || packDigests.none { it in appDigests }) {
            throw SecurityException("引擎包签名校验失败")
        }
        return PackInfo(
            versionName = info.versionName ?: "未知",
            versionCode = info.longVersionCode,
            apiVersion = api,
            file = apk,
        )
    }

    private fun certDigests(si: SigningInfo?): Set<String> {
        if (si == null) return emptySet()
        val sigs = if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
        return sigs?.map { sha256Hex(it.toByteArray()) }?.toSet().orEmpty()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /**
     * 加载插件：DexClassLoader 加载 dex/.so，反射创建带插件 APK 的 AssetManager（插件模型与
     * ML Kit 自带模型都在插件 APK 的 assets 里），再反射调用插件入口。
     */
    private fun loadPack(dir: File, apk: File): RecognitionEngine {
        // Android 14+ 要求动态加载的 dex 文件必须是只读的
        apk.setReadOnly()
        val libDir = File(dir, "lib").apply { mkdirs() }
        extractNativeLibs(apk, libDir)
        val odexDir = File(dir, "odex").apply { mkdirs() }
        val pluginAssets = createPluginAssetManager(apk)
        val loader = DexClassLoader(
            apk.absolutePath,
            odexDir.absolutePath,
            libDir.absolutePath,
            appContext.classLoader,
        )
        val pluginContext = PluginContext(appContext, pluginAssets, loader)
        val provider = loader.loadClass(ENGINE_PROVIDER_CLASS)
        val create = provider.getMethod("create", Context::class.java)
        val engine = create.invoke(null, pluginContext) as? RecognitionEngine
            ?: throw IllegalStateException("引擎入口返回类型不正确")
        return engine
    }

    /** 解出插件里的 arm64 原生库（已存在且大小一致则跳过） */
    private fun extractNativeLibs(apk: File, libDir: File) {
        ZipFile(apk).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                if (!e.name.startsWith("lib/arm64-v8a/") || !e.name.endsWith(".so")) continue
                val out = File(libDir, e.name.substringAfterLast('/'))
                if (out.exists() && out.length() == e.size) continue
                zip.getInputStream(e).use { input ->
                    out.outputStream().use { output -> input.copyTo(output) }
                }
                out.setReadOnly()
            }
        }
    }

    /**
     * 创建一个只加载插件 APK 的 AssetManager（不加载宿主资源，避免资源 id 冲突）。
     * 插件内模型 assets 需与宿主 assets 一样直接可见：Android 14+ 仍可反射调用 addAssetPath。
     */
    private fun createPluginAssetManager(apk: File): AssetManager {
        val cls = AssetManager::class.java
        val am = try {
            cls.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        } catch (e: Throwable) {
            throw IllegalStateException("无法创建插件资源管理器：${e.message}", e)
        }
        val addAssetPath = cls.getDeclaredMethod("addAssetPath", String::class.java).apply { isAccessible = true }
        val cookie = try {
            addAssetPath.invoke(am, apk.absolutePath) as Int
        } catch (e: Throwable) {
            throw IllegalStateException("无法加载插件资源：${e.message}", e)
        }
        if (cookie == 0) throw IllegalStateException("插件资源路径无效")
        return am
    }

    /** 从 GitHub Releases 里找最新的引擎包资产地址（资产名形如 cangtu-engine-1.0.0.zip） */
    private fun resolveEngineUrl(): String {
        val req = Request.Builder()
            .url(RELEASES_API)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "CangTu")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("获取引擎包信息失败：HTTP ${resp.code}")
            val body = resp.body?.string().orEmpty()
            val releases = JSONArray(body)
            for (i in 0 until releases.length()) {
                val assets = releases.getJSONObject(i).optJSONArray("assets") ?: continue
                for (j in 0 until assets.length()) {
                    val asset = assets.getJSONObject(j)
                    val name = asset.optString("name")
                    if (name.startsWith("cangtu-engine") && name.endsWith(".zip")) {
                        val url = asset.optString("browser_download_url")
                        if (url.isNotEmpty()) return url
                    }
                }
            }
        }
        throw IOException("发布页未找到引擎包")
    }

    /**
     * 给插件用的 Context：getAssets() 返回包含插件 APK 的 AssetManager，
     * getApplicationContext() 返回自身，确保 ML Kit 内部拿到的都是这个包装后的 Context。
     */
    private class PluginContext(
        base: Context,
        private val pluginAssets: AssetManager,
        private val pluginClassLoader: ClassLoader,
    ) : ContextWrapper(base) {
        // 对 ML Kit 隐藏 GMS：强制始终使用插件里打包的 bundled 人脸/OCR 模块，见 EnginePackageManager 注释
        private val pluginPackageManager = EnginePackageManager(base.packageManager)

        override fun getAssets(): AssetManager = pluginAssets
        override fun getApplicationContext(): Context = this
        override fun getPackageManager(): PackageManager = pluginPackageManager

        // ML Kit 用 DynamiteModule.getLocalVersion() 通过 Context.getClassLoader() 查找
        // com.google.android.gms.dynamite.descriptors.<module>.ModuleDescriptor，据此判断「本地已内置模型」；
        // 不返回插件的 ClassLoader 的话会以为本地没有模块，转而去 Play 服务下载而失败
        override fun getClassLoader(): ClassLoader = pluginClassLoader
    }

    private data class PackInfo(
        val versionName: String,
        val versionCode: Long,
        val apiVersion: Int,
        val file: File,
    )

    companion object {
        private const val TAG = "CangTu"
        const val ENGINE_PACKAGE = "com.cangtu.app.enginepack"
        const val ENGINE_PROVIDER_CLASS = "com.cangtu.app.analysis.EngineProvider"
        const val ENGINE_API_VERSION = 1
        private const val KEY_ENGINE_API = "com.cangtu.engine.api"
        private const val KEY_ACTIVE_DIR = "active_dir"
        private const val KEY_VERSION = "version"
        private const val KEY_VERSION_CODE = "version_code"
        private const val RELEASES_API = "https://api.github.com/repos/helloklf/PrivateAlbum/releases"
    }
}
