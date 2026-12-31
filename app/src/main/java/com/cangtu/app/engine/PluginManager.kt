package com.cangtu.app.engine

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.SigningInfo
import android.content.res.AssetManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.cangtu.app.AppFeatures
import com.cangtu.app.analysis.NoopRecognitionEngine
import com.cangtu.app.analysis.RecognitionEngine
import com.cangtu.app.image.ImageTool
import com.cangtu.app.image.WatermarkTool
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/** 可下载插件种类（识别引擎、超分等） */
enum class PluginKind(
    val id: String,
    val displayName: String,
    /** GitHub Release 附件名前缀，附件名形如 cangtu-engine-1.1.0-release.zip */
    val assetPrefix: String,
    /** 插件包 manifest 的 packageName，用于识别导入的 zip 属于哪种插件并做校验 */
    val packageName: String,
    /** 插件接口版本，宿主与插件必须一致 */
    val apiVersion: Int,
    /** 反射创建插件实现的入口类；运行时插件无需入口 */
    val entryClass: String?,
) {
    RUNTIME("runtime", "插件运行时", "cangtu-runtime", "com.cangtu.app.runtimepack", 1, null),
    ENGINE("engine", "识别引擎", "cangtu-engine", "com.cangtu.app.enginepack", 1, "com.cangtu.app.analysis.EngineProvider"),
    SR("sr", "超分增强", "cangtu-sr", "com.cangtu.app.srpack", 1, "com.cangtu.app.sr.SrProvider"),
    SR_NPU("sr_npu", "超分 NPU 加速", "cangtu-sr-qnn", "com.cangtu.app.srqnnpack", 1, "com.cangtu.app.srqnn.QnnSrProvider"),
    WM("wm", "去水印", "cangtu-wm", "com.cangtu.app.wmpack", 1, "com.cangtu.app.wm.WmProvider");

    /** 该插件是否适用于当前设备（骁龙 NPU 加速插件仅骁龙 8 系旗舰机型显示） */
    val supportedOnThisDevice: Boolean
        get() = this != SR_NPU || isQualcommFlagship()

    companion object {
        fun isQualcommFlagship(): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val model = Build.SOC_MODEL.orEmpty().uppercase()
                return model.startsWith("SM8") || model.startsWith("SC8")
            }
            // Android 11 及以下没有 SOC_MODEL，只能退化为按高通硬件粗判
            return Build.HARDWARE.orEmpty().contains("qcom", ignoreCase = true)
        }
    }
}

/** 单个插件的安装/加载状态（界面用） */
data class PluginState(
    /** 已安装的插件版本名；null 表示未安装 */
    val installedVersion: String? = null,
    val busy: Busy = Busy.NONE,
    /** 下载进度 0..1（仅 DOWNLOADING 时有效） */
    val progress: Float = 0f,
    /** 插件已成功加载（界面据此启用对应功能） */
    val active: Boolean = false,
    val error: String? = null,
) {
    enum class Busy { NONE, DOWNLOADING, INSTALLING, LOADING }
}

/**
 * 通用插件管理器（识别引擎、超分，以及后续的去水印等）。
 *
 * 插件包是用仓库同一签名打出来的 zip（内部是 APK 结构：dex/.so/assets，后缀 .zip 避免被误当成 App 安装）：
 * - 运行时插件：ONNX Runtime 的 Java 类与 arm64 原生库，供识别引擎 / 超分共享，避免重复打包约 28MB；
 * - 功能插件（识别引擎 / 超分）：自身的 dex、模型（assets）以及必要的原生库，通过反射入口类创建实现。
 *
 * 宿主把插件下载/导入到私有目录后：
 * 1. 校验包名、接口版本与签名（必须与宿主同签名）；
 * 2. 解出 arm64 .so，用 DexClassLoader(带 librarySearchPath) 加载插件 dex；
 *   依赖运行时的插件以运行时插件的 ClassLoader 作为父加载器，从而复用 ONNX Runtime；
 * 3. 用反射创建 AssetManager 并 addAssetPath 插件 APK，包装成 Context 供插件读取模型等 assets；
 * 4. 反射调用入口类拿到 [RecognitionEngine] / [ImageTool] 实现。
 *
 * 插件都不是独立 App：不安装、不出现在桌面或应用列表，进程内直接加载；卸载宿主即一并清除。
 */
class PluginManager(context: Context) {

    private val appContext = context.applicationContext
    private val pluginsRoot = File(appContext.filesDir, "plugins")
    private val prefs = appContext.getSharedPreferences("plugin_pack", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
    private val installMutex = Mutex()

    private val _states = MutableStateFlow(PluginKind.entries.associateWith { PluginState() })
    val states: StateFlow<Map<PluginKind, PluginState>> = _states.asStateFlow()

    /** 插件安装成功事件（启动时加载已安装插件不会触发）；识别引擎安装后界面据此触发重新分析 */
    val installEvents = MutableSharedFlow<PluginKind>(extraBufferCapacity = 4)

    /** 一次性提示（导入失败等），界面用 Toast 展示 */
    val notices = MutableSharedFlow<String>(extraBufferCapacity = 4)

    private val downloadJobs = ConcurrentHashMap<PluginKind, Job>()
    private val downloadCalls = ConcurrentHashMap<PluginKind, Call>()
    @Volatile
    private var releasesCache: String? = null

    @Volatile
    private var runtimeLoader: DexClassLoader? = null

    @Volatile
    private var activeEngine: RecognitionEngine = NoopRecognitionEngine()

    @Volatile
    private var activeImageTool: ImageTool? = null

    /** 骁龙 NPU 超分加速工具（QNN 插件，仅标准降噪模型；未安装时为 null） */
    @Volatile
    private var activeFastSrTool: ImageTool? = null

    /** 识别引擎插件的 ClassLoader：去水印插件借它复用 ML Kit OCR 做水印自动识别（未安装引擎时为空） */
    @Volatile
    private var engineLoader: DexClassLoader? = null

    @Volatile
    private var activeWatermarkTool: WatermarkTool? = null

    /** 启动时加载已有插件的完成信号：分析任务先等它，避免引擎还没加载完就按轻量模式扫完整个相册 */
    private val ready = CompletableDeferred<Unit>()

    /** 当前生效的识别引擎（未安装插件时为轻量实现） */
    val engine: RecognitionEngine get() = activeEngine

    /** 当前生效的图像处理工具（超分插件未安装/加载失败时为 null） */
    fun imageTool(): ImageTool? = activeImageTool

    /** 当前生效的骁龙 NPU 超分加速工具（NPU 插件未安装/加载失败时为 null） */
    fun fastSrTool(): ImageTool? = activeFastSrTool

    /** 当前生效的去水印工具（去水印插件未安装/加载失败时为 null） */
    fun watermarkTool(): WatermarkTool? = activeWatermarkTool

    fun stateOf(kind: PluginKind): PluginState = _states.value[kind] ?: PluginState()

    /** 等待启动加载完成并返回当前识别引擎 */
    suspend fun awaitActive(): RecognitionEngine {
        ready.await()
        return activeEngine
    }

    init {
        scope.launch {
            try {
                migrateLegacyEngine()
                loadInstalledOnStartup()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "启动加载插件失败", e)
            } finally {
                syncFeatures()
                ready.complete(Unit)
            }
        }
    }

    // ---------------- 启动加载 ----------------

    /** 旧版本把识别引擎装在 filesDir/engine + engine_pack 偏好里，迁移到新的多插件目录结构 */
    private fun migrateLegacyEngine() {
        val legacyPrefs = appContext.getSharedPreferences("engine_pack", Context.MODE_PRIVATE)
        val dirName = legacyPrefs.getString("active_dir", null) ?: return
        if (prefs.getString(keyActive(PluginKind.ENGINE), null) != null) return
        val src = File(File(appContext.filesDir, "engine"), dirName)
        if (!src.isDirectory) return
        val dstRoot = kindRoot(PluginKind.ENGINE).apply { mkdirs() }
        val dst = File(dstRoot, dirName)
        if (src.renameTo(dst) || dst.exists()) {
            prefs.edit()
                .putString(keyActive(PluginKind.ENGINE), dirName)
                .putString(keyVersion(PluginKind.ENGINE), legacyPrefs.getString("version", null))
                .putLong(keyVersionCode(PluginKind.ENGINE), legacyPrefs.getLong("version_code", 1))
                // 旧版引擎包自带 ONNX Runtime，不依赖运行时插件
                .putBoolean(keyRequiresRuntime(PluginKind.ENGINE), false)
                .apply()
            legacyPrefs.edit().clear().apply()
            Log.i(TAG, "已迁移旧版识别引擎插件目录：$dirName")
        }
    }

    private suspend fun loadInstalledOnStartup() {
        for (kind in PluginKind.entries) {
            val dirName = prefs.getString(keyActive(kind), null) ?: continue
            val dir = File(kindRoot(kind), dirName)
            val pack = File(dir, "pack.zip").takeIf { it.exists() } ?: File(dir, "pack.apk")
            if (!pack.exists()) {
                clearPrefs(kind)
                continue
            }
            val version = prefs.getString(keyVersion(kind), null)
            val requiresRuntime = prefs.getBoolean(keyRequiresRuntime(kind), false)
            updateState(kind) { it.copy(installedVersion = version, busy = PluginState.Busy.LOADING, error = null) }
            try {
                loadPlugin(kind, dir, pack, requiresRuntime)
                updateState(kind) { it.copy(busy = PluginState.Busy.NONE, active = true, error = null) }
                Log.i(TAG, "启动时已加载${kind.displayName} v$version")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "启动加载${kind.displayName}失败", e)
                updateState(kind) {
                    it.copy(
                        busy = PluginState.Busy.NONE,
                        active = isActive(kind),
                        error = "${kind.displayName}加载失败：${e.message ?: e.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    private suspend fun syncFeatures() {
        withContext(Dispatchers.Main.immediate) {
            AppFeatures.hasRecognitionEngine = activeEngine !is NoopRecognitionEngine
            AppFeatures.hasSuperResolution = activeImageTool != null || activeFastSrTool != null
            AppFeatures.hasCpuSuperResolution = activeImageTool != null
            AppFeatures.hasFastSuperResolution = activeFastSrTool != null
            AppFeatures.hasWatermarkRemoval = activeWatermarkTool != null
        }
    }

    // ---------------- 下载 / 导入 / 移除 ----------------

    /** 从 GitHub Releases 查找对应插件包并下载安装；需要运行时的插件会先自动安装运行时 */
    fun downloadAndInstall(kind: PluginKind) {
        if (stateOf(kind).busy != PluginState.Busy.NONE) return
        if (downloadJobs[kind]?.isActive == true) return
        downloadJobs[kind] = scope.launch {
            try {
                downloadAndInstallFlow(kind)
            } catch (e: CancellationException) {
                updateState(kind) { it.copy(busy = PluginState.Busy.NONE, progress = 0f) }
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "下载/安装${kind.displayName}失败", e)
                updateState(kind) {
                    it.copy(
                        busy = PluginState.Busy.NONE,
                        progress = 0f,
                        active = isActive(kind),
                        error = "下载失败：${e.message ?: e.javaClass.simpleName}",
                    )
                }
            } finally {
                downloadJobs.remove(kind)
            }
        }
    }

    private suspend fun downloadAndInstallFlow(kind: PluginKind) {
        if (kind != PluginKind.RUNTIME && needsRuntime(kind) && runtimeLoader == null) {
            try {
                downloadAndInstallFlow(PluginKind.RUNTIME)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                updateState(PluginKind.RUNTIME) {
                    it.copy(busy = PluginState.Busy.NONE, progress = 0f, error = "下载失败：${e.message ?: e.javaClass.simpleName}")
                }
                throw IllegalStateException("插件运行时安装失败：${e.message ?: e.javaClass.simpleName}", e)
            }
            if (runtimeLoader == null) {
                val err = stateOf(PluginKind.RUNTIME).error ?: "加载失败"
                throw IllegalStateException("插件运行时安装失败：$err")
            }
        }
        updateState(kind) { it.copy(busy = PluginState.Busy.DOWNLOADING, progress = 0f, error = null) }
        val url = resolvePluginUrl(kind)
        val tmp = File(pluginsRoot.apply { mkdirs() }, "download-${kind.id}.tmp")
        tmp.delete()
        Log.i(TAG, "开始下载${kind.displayName}：$url")
        val call = http.newCall(Request.Builder().url(url).header("User-Agent", "CangTu").build())
        downloadCalls[kind] = call
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                val body = resp.body ?: throw IOException("空响应")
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
                                updateState(kind) { it.copy(progress = p) }
                            }
                        }
                    }
                }
            }
        } finally {
            downloadCalls.remove(kind)
        }
        currentCoroutineContext().ensureActive()
        updateState(kind) { it.copy(busy = PluginState.Busy.INSTALLING, progress = 0f) }
        val info = verifyPack(tmp)
        if (info.kind != kind) throw IllegalArgumentException("不是${kind.displayName}插件包")
        installVerified(tmp, info)
        tmp.delete()
    }

    /** 取消正在进行的下载（已开始安装则不可取消） */
    fun cancelDownload(kind: PluginKind) {
        downloadCalls[kind]?.cancel()
        downloadJobs[kind]?.cancel()
    }

    /** 从本地文件导入插件包：根据 zip 内的包名自动识别是哪种插件，要求先安装运行时插件 */
    fun installFromUri(uri: Uri) {
        scope.launch {
            val tmp = File(pluginsRoot.apply { mkdirs() }, "import-${System.currentTimeMillis()}.tmp")
            var kind: PluginKind? = null
            try {
                withContext(Dispatchers.IO) {
                    val input = appContext.contentResolver.openInputStream(uri)
                        ?: throw IOException("无法读取所选文件")
                    input.use { i ->
                        tmp.outputStream().use { o -> i.copyTo(o) }
                    }
                }
                kind = detectKind(tmp)
                if (stateOf(kind).busy != PluginState.Busy.NONE) throw IllegalStateException("该插件正在安装或下载中")
                updateState(kind) { it.copy(busy = PluginState.Busy.INSTALLING, progress = 0f, error = null) }
                val info = verifyPack(tmp)
                if (info.requiresRuntime && kind != PluginKind.RUNTIME && runtimeLoader == null) {
                    throw IllegalStateException("请先安装插件运行时（cangtu-runtime）")
                }
                if (!installVerified(tmp, info)) {
                    notices.tryEmit("导入失败：${stateOf(kind).error ?: "安装失败"}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "导入插件失败", e)
                val msg = e.message ?: e.javaClass.simpleName
                kind?.let { k ->
                    updateState(k) {
                        it.copy(
                            busy = PluginState.Busy.NONE,
                            progress = 0f,
                            active = isActive(k),
                            error = "导入失败：$msg",
                        )
                    }
                }
                notices.tryEmit("导入失败：$msg")
            } finally {
                tmp.delete()
            }
        }
    }

    /** 移除插件；移除运行时插件会同时移除依赖它的功能插件 */
    fun uninstall(kind: PluginKind) {
        scope.launch {
            installMutex.withLock {
                withContext(Dispatchers.IO) {
                    if (kind == PluginKind.RUNTIME) {
                        uninstallInternal(PluginKind.WM)
                        uninstallInternal(PluginKind.SR)
                        uninstallInternal(PluginKind.ENGINE)
                    }
                    uninstallInternal(kind)
                    syncFeatures()
                }
            }
        }
    }

    private fun uninstallInternal(kind: PluginKind) {
        when (kind) {
            PluginKind.ENGINE -> {
                val old = activeEngine
                activeEngine = NoopRecognitionEngine()
                engineLoader = null
                if (old !is NoopRecognitionEngine) runCatching { old.close() }
            }
            PluginKind.SR -> {
                val old = activeImageTool
                activeImageTool = null
                if (old != null) runCatching { old.close() }
            }
            PluginKind.SR_NPU -> {
                val old = activeFastSrTool
                activeFastSrTool = null
                if (old != null) runCatching { old.close() }
            }
            PluginKind.WM -> {
                val old = activeWatermarkTool
                activeWatermarkTool = null
                if (old != null) runCatching { old.close() }
            }
            PluginKind.RUNTIME -> runtimeLoader = null
        }
        clearPrefs(kind)
        kindRoot(kind).listFiles()?.forEach { it.deleteRecursively() }
        updateState(kind) { PluginState() }
        Log.i(TAG, "已移除${kind.displayName}")
    }

    fun clearError(kind: PluginKind) {
        updateState(kind) { it.copy(error = null) }
    }

    // ---------------- 安装 / 加载 ----------------

    private suspend fun installVerified(src: File, info: PackInfo): Boolean = installMutex.withLock {
        withContext(Dispatchers.IO) {
            val kind = info.kind
            updateState(kind) { it.copy(busy = PluginState.Busy.INSTALLING, progress = 0f, error = null) }
            try {
                if (info.requiresRuntime && kind != PluginKind.RUNTIME && runtimeLoader == null) {
                    throw IllegalStateException("需要先安装插件运行时")
                }
                val root = kindRoot(kind).apply { mkdirs() }
                val dir = File(root, "v${info.versionCode}-${System.currentTimeMillis()}").apply {
                    deleteRecursively()
                    mkdirs()
                }
                val pack = File(dir, "pack.zip")
                src.copyTo(pack, overwrite = true)
                pack.setReadOnly()
                val libDir = File(dir, "lib").apply { mkdirs() }
                extractNativeLibs(pack, libDir)

                updateState(kind) { it.copy(busy = PluginState.Busy.LOADING) }
                loadPlugin(kind, dir, pack, info.requiresRuntime)

                prefs.edit()
                    .putString(keyActive(kind), dir.name)
                    .putString(keyVersion(kind), info.versionName)
                    .putLong(keyVersionCode(kind), info.versionCode)
                    .putBoolean(keyRequiresRuntime(kind), info.requiresRuntime)
                    .apply()
                root.listFiles()?.forEach { f -> if (f != dir) f.deleteRecursively() }
                updateState(kind) {
                    it.copy(
                        installedVersion = info.versionName,
                        busy = PluginState.Busy.NONE,
                        progress = 0f,
                        active = true,
                        error = null,
                    )
                }
                Log.i(TAG, "${kind.displayName}安装成功：v${info.versionName} (${info.versionCode})，接口 v${info.apiVersion}")
                installEvents.tryEmit(kind)
                // 先更新状态再刷新 AppFeatures，让界面组合时读到一致的状态
                withContext(Dispatchers.Main.immediate) {
                    AppFeatures.hasRecognitionEngine = activeEngine !is NoopRecognitionEngine
                    AppFeatures.hasSuperResolution = activeImageTool != null || activeFastSrTool != null
                    AppFeatures.hasCpuSuperResolution = activeImageTool != null
                    AppFeatures.hasFastSuperResolution = activeFastSrTool != null
                    AppFeatures.hasWatermarkRemoval = activeWatermarkTool != null
                }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "${kind.displayName}安装失败", e)
                updateState(kind) {
                    it.copy(
                        busy = PluginState.Busy.NONE,
                        progress = 0f,
                        active = isActive(kind),
                        error = "安装失败：${e.message ?: e.javaClass.simpleName}",
                    )
                }
                false
            }
        }
    }

    /** 只解析包名判断插件种类（导入时先确定错误该展示在哪个插件上） */
    private fun detectKind(pack: File): PluginKind {
        if (!pack.isFile || pack.length() < 1024 * 1024L) throw IllegalArgumentException("插件包文件不完整")
        val info = appContext.packageManager.getPackageArchiveInfo(pack.absolutePath, 0)
            ?: throw IllegalArgumentException("插件包格式无效")
        return PluginKind.entries.firstOrNull { it.packageName == info.packageName }
            ?: throw IllegalArgumentException("不是藏图的插件包")
    }

    /** 校验插件包的包名、接口版本与签名，不通过直接抛异常 */
    private fun verifyPack(pack: File): PackInfo {
        if (!pack.isFile || pack.length() < 1024 * 1024L) throw IllegalArgumentException("插件包文件不完整")
        val pm = appContext.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_META_DATA
        val info: PackageInfo = pm.getPackageArchiveInfo(pack.absolutePath, flags)
            ?: throw IllegalArgumentException("插件包格式无效")
        val kind = PluginKind.entries.firstOrNull { it.packageName == info.packageName }
            ?: throw IllegalArgumentException("不是藏图的插件包")
        val meta = info.applicationInfo?.metaData
        val api = meta?.getInt(KEY_PLUGIN_API, 0)?.takeIf { it > 0 }
            ?: meta?.getInt(KEY_ENGINE_API, 0)
            ?: 0
        if (api != kind.apiVersion) {
            throw IllegalArgumentException("${kind.displayName}版本不兼容（需要接口 v${kind.apiVersion}，实际 v$api）")
        }
        val requiresRuntime = meta?.getBoolean(KEY_REQUIRES_RUNTIME, false) ?: false
        val appDigests = runCatching {
            certDigests(pm.getPackageInfo(appContext.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo)
        }.getOrDefault(emptySet())
        val packDigests = certDigests(info.signingInfo)
        if (appDigests.isEmpty() || packDigests.none { it in appDigests }) {
            throw SecurityException("插件包签名校验失败")
        }
        return PackInfo(
            kind = kind,
            versionName = info.versionName ?: "未知",
            versionCode = info.longVersionCode,
            apiVersion = api,
            requiresRuntime = requiresRuntime,
            file = pack,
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
     * 加载插件：DexClassLoader 加载 dex/.so（依赖运行时时以运行时插件的 ClassLoader 为父加载器，
     * 复用 ONNX Runtime），反射创建带插件 APK 的 AssetManager（模型等 assets 都在插件 APK 里），
     * 再反射调用插件入口创建实现。
     */
    private fun loadPlugin(kind: PluginKind, dir: File, pack: File, requiresRuntime: Boolean) {
        // Android 14+ 要求动态加载的 dex 文件必须是只读的
        pack.setReadOnly()
        val libDir = File(dir, "lib").apply { mkdirs() }
        extractNativeLibs(pack, libDir)
        val odexDir = File(dir, "odex").apply { mkdirs() }
        when (kind) {
            PluginKind.RUNTIME -> {
                val loader = DexClassLoader(pack.absolutePath, odexDir.absolutePath, libDir.absolutePath, appContext.classLoader)
                // 确认运行时里确实有 ONNX Runtime 类，避免装了一个损坏的包导致后面插件加载时才报错
                runCatching { loader.loadClass("ai.onnxruntime.OrtEnvironment") }
                    .getOrElse { throw IllegalStateException("运行时插件缺少 ONNX Runtime：${it.message}", it) }
                runtimeLoader = loader
            }
            PluginKind.ENGINE -> {
                if (requiresRuntime && runtimeLoader == null) throw IllegalStateException("需要先安装插件运行时")
                val pluginAssets = createPluginAssetManager(pack)
                val loader = DexClassLoader(
                    pack.absolutePath,
                    odexDir.absolutePath,
                    libDir.absolutePath,
                    runtimeLoader ?: appContext.classLoader,
                )
                val pluginContext = PluginContext(appContext, pluginAssets, loader)
                val provider = loader.loadClass(kind.entryClass!!)
                val create = provider.getMethod("create", Context::class.java)
                val engine = create.invoke(null, pluginContext) as? RecognitionEngine
                    ?: throw IllegalStateException("插件入口返回类型不正确")
                val old = activeEngine
                activeEngine = engine
                engineLoader = loader
                if (old !is NoopRecognitionEngine) runCatching { old.close() }
            }
            PluginKind.SR -> {
                if (requiresRuntime && runtimeLoader == null) throw IllegalStateException("需要先安装插件运行时")
                val pluginAssets = createPluginAssetManager(pack)
                val loader = DexClassLoader(
                    pack.absolutePath,
                    odexDir.absolutePath,
                    libDir.absolutePath,
                    runtimeLoader ?: appContext.classLoader,
                )
                val pluginContext = PluginContext(appContext, pluginAssets, loader)
                val provider = loader.loadClass(kind.entryClass!!)
                val create = provider.getMethod("create", Context::class.java)
                val tool = create.invoke(null, pluginContext) as? ImageTool
                    ?: throw IllegalStateException("插件入口返回类型不正确")
                val old = activeImageTool
                activeImageTool = tool
                if (old != null) runCatching { old.close() }
            }
            PluginKind.SR_NPU -> {
                // 骁龙 QNN 超分插件自带 TFLite + QNN runtime，不依赖运行时插件
                val pluginAssets = createPluginAssetManager(pack)
                val loader = DexClassLoader(
                    pack.absolutePath,
                    odexDir.absolutePath,
                    libDir.absolutePath,
                    appContext.classLoader,
                )
                // 把插件解压出的 lib 目录作为 Context.applicationInfo.nativeLibraryDir，供 QNN delegate 定位厂商库
                val pluginContext = PluginContext(appContext, pluginAssets, loader, libDir)
                val provider = loader.loadClass(kind.entryClass!!)
                val create = provider.getMethod("create", Context::class.java)
                val tool = create.invoke(null, pluginContext) as? ImageTool
                    ?: throw IllegalStateException("插件入口返回类型不正确")
                val old = activeFastSrTool
                activeFastSrTool = tool
                if (old != null) runCatching { old.close() }
            }
            PluginKind.WM -> {
                if (requiresRuntime && runtimeLoader == null) throw IllegalStateException("需要先安装插件运行时")
                val pluginAssets = createPluginAssetManager(pack)
                // 优先以识别引擎插件的 ClassLoader 为父加载器：这样能复用其中的 ML Kit OCR 做水印自动识别；
                // 未安装识别引擎时退回到运行时插件（只有 ONNX Runtime，自动识别会跳过，由用户手动框选）
                val parent = engineLoader ?: runtimeLoader
                    ?: throw IllegalStateException("需要先安装插件运行时")
                val loader = DexClassLoader(
                    pack.absolutePath,
                    odexDir.absolutePath,
                    libDir.absolutePath,
                    parent,
                )
                val pluginContext = PluginContext(appContext, pluginAssets, loader)
                val provider = loader.loadClass(kind.entryClass!!)
                val create = provider.getMethod("create", Context::class.java)
                val tool = create.invoke(null, pluginContext) as? WatermarkTool
                    ?: throw IllegalStateException("插件入口返回类型不正确")
                val old = activeWatermarkTool
                activeWatermarkTool = tool
                if (old != null) runCatching { old.close() }
            }
        }
    }

    /** 解出插件里的 arm64 原生库（已存在且大小一致则跳过） */
    private fun extractNativeLibs(pack: File, libDir: File) {
        ZipFile(pack).use { zip ->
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
    private fun createPluginAssetManager(pack: File): AssetManager {
        val cls = AssetManager::class.java
        val am = try {
            cls.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        } catch (e: Throwable) {
            throw IllegalStateException("无法创建插件资源管理器：${e.message}", e)
        }
        val addAssetPath = cls.getDeclaredMethod("addAssetPath", String::class.java).apply { isAccessible = true }
        val cookie = try {
            addAssetPath.invoke(am, pack.absolutePath) as Int
        } catch (e: Throwable) {
            throw IllegalStateException("无法加载插件资源：${e.message}", e)
        }
        if (cookie == 0) throw IllegalStateException("插件资源路径无效")
        return am
    }

    /** 从 GitHub Releases 里找插件包资产地址（资产名形如 cangtu-sr-1.0.0-release.zip） */
    private fun resolvePluginUrl(kind: PluginKind): String {
        val body = releasesCache ?: fetchReleases().also { releasesCache = it }
        val releases = JSONArray(body)
        for (i in 0 until releases.length()) {
            val assets = releases.getJSONObject(i).optJSONArray("assets") ?: continue
            for (j in 0 until assets.length()) {
                val asset = assets.getJSONObject(j)
                val name = asset.optString("name")
                val prefix = kind.assetPrefix
                // 资产名必须形如 cangtu-sr-1.1.0-release.zip，避免 cangtu-sr 误匹配 cangtu-sr-qnn-*.zip
                val nameMatches = name.startsWith("$prefix-") && name.endsWith(".zip") &&
                    name.length > prefix.length + 1 && name[prefix.length + 1].isDigit()
                if (nameMatches) {
                    val url = asset.optString("browser_download_url")
                    if (url.isNotEmpty()) return url
                }
            }
        }
        throw IOException("发布页未找到${kind.displayName}插件包")
    }

    private fun fetchReleases(): String {
        val req = Request.Builder()
            .url(RELEASES_API)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "CangTu")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("获取插件信息失败：HTTP ${resp.code}")
            return resp.body?.string().orEmpty()
        }
    }

    /**
     * 给插件用的 Context：getAssets() 返回包含插件 APK 的 AssetManager，
     * getApplicationContext() 返回自身，确保 ML Kit 内部拿到的都是这个包装后的 Context。
     */
    private class PluginContext(
        base: Context,
        private val pluginAssets: AssetManager,
        private val pluginClassLoader: ClassLoader,
        /** 非空时把 applicationInfo.nativeLibraryDir 指到插件的 .so 解压目录（QNN delegate 需要） */
        private val pluginNativeLibDir: File? = null,
    ) : ContextWrapper(base) {
        // 对 ML Kit 隐藏 GMS：强制始终使用插件里打包的 bundled 人脸/OCR 模块，见 EnginePackageManager 注释
        private val pluginPackageManager = EnginePackageManager(base.packageManager)

        override fun getApplicationInfo(): ApplicationInfo {
            val info = ApplicationInfo(super.getApplicationInfo())
            if (pluginNativeLibDir != null) info.nativeLibraryDir = pluginNativeLibDir.absolutePath
            return info
        }

        override fun getAssets(): AssetManager = pluginAssets
        override fun getApplicationContext(): Context = this
        override fun getPackageManager(): PackageManager = pluginPackageManager

        // ML Kit 用 DynamiteModule.getLocalVersion() 通过 Context.getClassLoader() 查找
        // com.google.android.gms.dynamite.descriptors.<module>.ModuleDescriptor，据此判断「本地已内置模型」；
        // 不返回插件的 ClassLoader 的话会以为本地没有模块，转而去 Play 服务下载而失败
        override fun getClassLoader(): ClassLoader = pluginClassLoader
    }

    private data class PackInfo(
        val kind: PluginKind,
        val versionName: String,
        val versionCode: Long,
        val apiVersion: Int,
        val requiresRuntime: Boolean,
        val file: File,
    )

    // ---------------- 内部工具 ----------------

    private fun kindRoot(kind: PluginKind): File = File(pluginsRoot, kind.id)

    /**
     * 识别引擎/超分/去水印需要运行时插件（旧版引擎包自带 ORT 的情况由 requiresRuntime=false 兼容）；
     * 骁龙 NPU 超分插件自带 TFLite + QNN runtime，不依赖运行时插件
     */
    private fun needsRuntime(kind: PluginKind): Boolean =
        kind != PluginKind.RUNTIME && kind != PluginKind.SR_NPU

    private fun isActive(kind: PluginKind): Boolean = when (kind) {
        PluginKind.RUNTIME -> runtimeLoader != null
        PluginKind.ENGINE -> activeEngine !is NoopRecognitionEngine
        PluginKind.SR -> activeImageTool != null
        PluginKind.SR_NPU -> activeFastSrTool != null
        PluginKind.WM -> activeWatermarkTool != null
    }

    private fun updateState(kind: PluginKind, transform: (PluginState) -> PluginState) {
        _states.update { map -> map + (kind to transform(map[kind] ?: PluginState())) }
    }

    private fun keyActive(kind: PluginKind) = "active_dir_${kind.id}"
    private fun keyVersion(kind: PluginKind) = "version_${kind.id}"
    private fun keyVersionCode(kind: PluginKind) = "version_code_${kind.id}"
    private fun keyRequiresRuntime(kind: PluginKind) = "requires_runtime_${kind.id}"

    private fun clearPrefs(kind: PluginKind) {
        prefs.edit()
            .remove(keyActive(kind))
            .remove(keyVersion(kind))
            .remove(keyVersionCode(kind))
            .remove(keyRequiresRuntime(kind))
            .apply()
    }

    companion object {
        private const val TAG = "CangTu"
        private const val KEY_PLUGIN_API = "com.cangtu.plugin.api"
        private const val KEY_ENGINE_API = "com.cangtu.engine.api"
        private const val KEY_REQUIRES_RUNTIME = "com.cangtu.plugin.requiresRuntime"
        private const val RELEASES_API = "https://api.github.com/repos/helloklf/PrivateAlbum/releases"
    }
}
