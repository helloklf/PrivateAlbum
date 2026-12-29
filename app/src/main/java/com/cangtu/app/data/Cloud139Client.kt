package com.cangtu.app.data

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * 中移云盘（新个人云）API 客户端。
 *
 * 非官方接口：参考开源项目 AList/OpenList 的 drivers/中移云盘驱动（Go）移植而来，仅用于个人账号备份。
 * - 认证：Authorization: Basic <base64("pc:账号:token|...|过期毫秒")>
 * - 签名：Mcloud-Sign = "{ts},{rand},{calSign(body, ts, rand)}"
 * - 上传：/file/create 申请上传地址 → PUT 分片到预签名直链 → /file/complete
 *   （相同内容 hash 命中时云端直接秒传，不发文件数据）
 */
class Cloud139Client(
    initialToken: String,
    private val onTokenRefreshed: (token: String, expiresAt: Long) -> Unit = { _, _ -> },
    private val http: OkHttpClient = defaultHttp,
) {
    class CloudException(message: String, val code: String = "") : Exception(message)
    class AuthExpiredException(message: String) : Exception(message)

    private var token: String = initialToken.trim().removePrefix("Basic ").trim()
    private var account: String = ""
    private var personalHost: String = ""

    /** 解析 token、必要时自动续期并解析个人云域名；返回账号。token 过期抛 [AuthExpiredException] */
    suspend fun prepare(): String = withContext(Dispatchers.IO) {
        val parsed = Cloud139Store.parseToken(token)
        account = parsed?.first.orEmpty()
        val expire = parsed?.second ?: 0L
        if (expire > 0) {
            val left = expire - System.currentTimeMillis()
            if (left < 0) throw AuthExpiredException("中移云盘授权已过期")
            if (left < REFRESH_BEFORE_MS) {
                Log.i(TAG, "中移云盘 token 剩余不足 15 天，尝试自动续期")
                runCatching { refreshToken() }
                    .onSuccess { Log.i(TAG, "中移云盘 token 续期成功") }
                    .onFailure { Log.w(TAG, "中移云盘 token 续期失败，继续使用旧 token", it) }
            }
        }
        if (account.isEmpty()) throw AuthExpiredException("中移云盘授权信息无效")
        Log.i(TAG, "中移云盘 prepare: account=${Cloud139Store.maskAccount(account)}, expireLeftMin=${if (expire > 0) (expire - System.currentTimeMillis()) / 60000 else -1}")
        personalHost = ""
        ensurePersonalHost()
        Log.i(TAG, "中移云盘 prepare: personalHost=$personalHost")
        account
    }

    /** 验证 token 是否有效（顺带拿到账号）；失败抛异常 */
    suspend fun validate(): String = withContext(Dispatchers.IO) {
        prepare()
        listFiles("/", 1)
        account
    }

    // ---------------- 目录 / 上传 ----------------

    /** 在 parentId 下找名为 name 的文件夹，不存在则创建，返回文件夹 fileId */
    suspend fun ensureFolder(parentId: String, name: String): String = withContext(Dispatchers.IO) {
        findChildFolder(parentId, name)?.let { return@withContext it }
        personalPost(
            "/file/create",
            JSONObject().apply {
                put("parentFileId", parentId)
                put("name", name)
                put("description", "")
                put("type", "folder")
                put("fileRenameMode", "force_rename")
            },
        )
        findChildFolder(parentId, name) ?: throw CloudException("创建云盘目录失败：$name")
    }

    private fun listFiles(parentId: String, pageSize: Int = 100, cursor: String = ""): JSONObject? {
        val body = JSONObject().apply {
            put("imageThumbnailStyleList", JSONArray().put("Small").put("Large"))
            put("orderBy", "updated_at")
            put("orderDirection", "DESC")
            put("pageInfo", JSONObject().apply {
                put("pageCursor", cursor)
                put("pageSize", pageSize)
            })
            put("parentFileId", parentId)
        }
        return personalPost("/file/list", body, needData = true)
    }

    private fun findChildFolder(parentId: String, name: String): String? {
        var cursor = ""
        var guard = 0
        while (guard++ < 50) {
            val data = listFiles(parentId, 100, cursor) ?: return null
            val items = data.optJSONArray("items") ?: JSONArray()
            for (i in 0 until items.length()) {
                val it = items.optJSONObject(i) ?: continue
                if (it.optString("type") == "folder" && it.optString("name") == name) {
                    return it.optString("fileId").takeIf { id -> id.isNotEmpty() }
                }
            }
            cursor = nextCursor(data)
            if (cursor.isEmpty()) break
        }
        return null
    }

    /** 中移云盘接口可能返回 "nextPageCursor": null，Android 的 optString 会变成字符串 "null"，
     *  再拿去请求下一页会报「游标已过期」，这里统一当空处理 */
    private fun nextCursor(data: JSONObject): String =
        if (data.isNull("nextPageCursor")) "" else data.optString("nextPageCursor").takeIf { it != "null" }.orEmpty()

    /** 在 parentId 下按名字找文件夹（不创建）；找不到返回 null */
    suspend fun findFolder(parentId: String, name: String): String? = withContext(Dispatchers.IO) {
        findChildFolder(parentId, name)
    }

    data class CloudFileInfo(
        val fileId: String,
        val name: String,
        val size: Long,
        val isFolder: Boolean,
        val thumbnailUrl: String = "",
    )

    /** 从 /file/list 返回的条目里取缩略图直链（优先 Large，其次 Small，再任意一个） */
    private fun pickThumbnailUrl(item: JSONObject): String {
        fun clean(raw: String?): String {
            val u = raw?.trim().orEmpty()
            return if (u.isNotEmpty() && u != "null" && u.startsWith("http")) u else ""
        }
        val byStyle = HashMap<String, String>()
        // thumbnailUrls: [{"style":"Small","url":"..."},{"style":"Large","url":"..."}]
        val arr = item.optJSONArray("thumbnailUrls")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val style = o.optString("style")
                val url = clean(if (o.isNull("url")) "" else o.optString("url"))
                if (url.isNotEmpty()) byStyle[style] = url
            }
        }
        // 兼容 thumbnailUrls 为 {"Large":"...","Small":"..."} 对象的情况
        val obj = item.optJSONObject("thumbnailUrls")
        if (obj != null) {
            for (k in obj.keys()) {
                val url = clean(if (obj.isNull(k)) "" else obj.optString(k))
                if (url.isNotEmpty()) byStyle[k] = url
            }
        }
        // 兼容直接挂在条目上的字段
        for (k in listOf("thumbnailUrl", "largeThumbnailUrl", "smallThumbnailUrl")) {
            val url = clean(if (item.isNull(k)) "" else item.optString(k))
            if (url.isNotEmpty()) byStyle.putIfAbsent(k, url)
        }
        return byStyle["Large"] ?: byStyle["large"] ?: byStyle["Small"] ?: byStyle["small"]
            ?: byStyle.values.firstOrNull().orEmpty()
    }

    /** 分页列出 parentId 下的全部文件/文件夹（先尝试大页减少请求数，服务端不接受时退回 100） */
    suspend fun listAllFiles(parentId: String): List<CloudFileInfo> = withContext(Dispatchers.IO) {
        val out = ArrayList<CloudFileInfo>()
        var cursor = ""
        var guard = 0
        var pageSize = 500
        while (guard++ < 200) {
            val data = try {
                listFiles(parentId, pageSize, cursor)
            } catch (e: AuthExpiredException) {
                throw e
            } catch (e: CloudException) {
                if (pageSize > 100) {
                    Log.w(TAG, "中移云盘列表 pageSize=$pageSize 不被接受，回退 100：${e.message}")
                    pageSize = 100
                    listFiles(parentId, 100, cursor)
                } else {
                    throw e
                }
            } ?: break
            val items = data.optJSONArray("items") ?: JSONArray()
            for (i in 0 until items.length()) {
                val it = items.optJSONObject(i) ?: continue
                val id = it.optString("fileId")
                val name = it.optString("name")
                if (id.isEmpty() || name.isEmpty()) continue
                val isFolder = it.optString("type") == "folder"
                out.add(
                    CloudFileInfo(
                        fileId = id,
                        name = name,
                        size = it.optLong("size", 0L),
                        isFolder = isFolder,
                        thumbnailUrl = if (isFolder) "" else pickThumbnailUrl(it),
                    ),
                )
            }
            cursor = nextCursor(data)
            if (cursor.isEmpty()) break
        }
        out
    }

    /** 获取 fileId 的下载直链（用于在线播放 / 下载） */
    suspend fun getDownloadUrl(fileId: String): String = withContext(Dispatchers.IO) {
        val data = personalPost(
            "/file/getDownloadUrl",
            JSONObject().apply { put("fileId", fileId) },
            needData = true,
        ) ?: throw CloudException("获取下载地址失败")
        Log.i(TAG, "中移云盘 getDownloadUrl fields: " + data.keys().asSequence().joinToString { k ->
            "$k=" + if (data.isNull(k)) "null" else "set"
        })
        // optString 对 JSON null 会返回字符串 "null"，这里必须当空处理，否则会拿 "null" 当 URL
        fun field(key: String): String = if (data.isNull(key)) "" else data.optString(key)
        sequenceOf("cdnUrl", "url", "downloadUrl", "downloadURL", "cdnDownloadUrl")
            .map { field(it) }
            .firstOrNull { it.isNotBlank() && it != "null" }
            ?: throw CloudException("云端未返回下载地址")
    }

    /** 获取 fileId 的下载直链并下载到 dest 临时文件 */
    suspend fun downloadFile(fileId: String, dest: File): Unit = withContext(Dispatchers.IO) {
        val url = getDownloadUrl(fileId)
        dest.delete()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", DESKTOP_UA)
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw CloudException("下载失败：HTTP ${resp.code}")
            val body = resp.body ?: throw CloudException("下载内容为空")
            dest.outputStream().use { out -> body.byteStream().copyTo(out) }
        }
        if (!dest.exists() || dest.length() <= 0) throw CloudException("下载内容为空")
    }

    data class UploadResult(val fileId: String, val remoteName: String)

    /**
     * 上传一个文件到 parentId 目录。支持秒传/已存在（同名同 hash 直接完成）。
     * file 为本地临时文件（先算好 SHA-256）。
     */
    suspend fun uploadFile(
        parentId: String,
        name: String,
        file: File,
        sha256: String,
    ): UploadResult = withContext(Dispatchers.IO) {
        val size = file.length()
        val partSize = DEFAULT_PART_SIZE
        var partCount = ((size + partSize - 1) / partSize).toInt()
        if (partCount <= 0) partCount = 1
        val partInfos = JSONArray()
        for (i in 0 until partCount) {
            val start = i.toLong() * partSize
            val len = minOf(partSize, size - start)
            partInfos.put(partJson(i, start, len))
        }
        val createResp = personalPost(
            "/file/create",
            JSONObject().apply {
                put("contentHash", sha256)
                put("contentHashAlgorithm", "SHA256")
                put("contentType", "application/octet-stream")
                put("parallelUpload", false)
                put("partInfos", partInfos)
                put("size", size)
                put("parentFileId", parentId)
                put("name", name)
                put("type", "file")
                put("fileRenameMode", "auto_rename")
            },
            needData = true,
        ) ?: throw CloudException("上传初始化失败")

        val fileId = createResp.optString("fileId")
        val uploadId = createResp.optString("uploadId")
        val remoteName = createResp.optString("fileName").ifEmpty { name }

        // 云端已有同名同内容文件
        if (createResp.optBoolean("exist")) return@withContext UploadResult(fileId, remoteName)

        val returnedParts = createResp.optJSONArray("partInfos")
        if (returnedParts == null || returnedParts.length() == 0) {
            // 秒传命中：无需上传文件内容
            if (createResp.optBoolean("rapidUpload")) return@withContext UploadResult(fileId, remoteName)
            throw CloudException("中移云盘未返回上传地址")
        }

        val uploadUrls = HashMap<Int, String>()
        for (i in 0 until returnedParts.length()) {
            val p = returnedParts.optJSONObject(i) ?: continue
            uploadUrls[p.optInt("partNumber")] = p.optString("uploadUrl")
        }
        // 超过 100 个分片时继续申请上传地址（照片走不到这里，保留兼容）
        var fetched = returnedParts.length()
        while (fetched < partCount) {
            val batch = JSONArray()
            val end = minOf(fetched + 100, partCount)
            for (i in fetched until end) {
                val start = i.toLong() * partSize
                val len = minOf(partSize, size - start)
                batch.put(partJson(i, start, len))
            }
            val more = personalPost(
                "/file/getUploadUrl",
                JSONObject().apply {
                    put("fileId", fileId)
                    put("uploadId", uploadId)
                    put("partInfos", batch)
                    put("commonAccountInfo", JSONObject().apply {
                        put("account", account)
                        put("accountType", 1)
                    })
                },
                needData = true,
            )
            val arr = more?.optJSONArray("partInfos") ?: break
            for (i in 0 until arr.length()) {
                val p = arr.optJSONObject(i) ?: continue
                uploadUrls[p.optInt("partNumber")] = p.optString("uploadUrl")
            }
            fetched = end
        }

        for (i in 0 until partCount) {
            val partNumber = i + 1
            val url = uploadUrls[partNumber] ?: throw CloudException("缺少分片上传地址（$partNumber/$partCount）")
            val start = i.toLong() * partSize
            val len = minOf(partSize, size - start)
            putPart(url, file, start, len)
        }

        personalPost(
            "/file/complete",
            JSONObject().apply {
                put("contentHash", sha256)
                put("contentHashAlgorithm", "SHA256")
                put("fileId", fileId)
                put("uploadId", uploadId)
            },
        )
        UploadResult(fileId, remoteName)
    }

    private fun partJson(index: Int, start: Long, len: Long): JSONObject =
        JSONObject().apply {
            put("partNumber", index + 1)
            put("partSize", len)
            put("parallelHashCtx", JSONObject().put("partOffset", start))
        }

    private fun putPart(url: String, file: File, offset: Long, length: Long) {
        val req = Request.Builder()
            .url(url)
            .put(SliceRequestBody(file, offset, length))
            .header("Content-Type", "application/octet-stream")
            .header("Origin", "https://yun.139.com")
            .header("Referer", "https://yun.139.com/")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw CloudException("上传分片失败：HTTP ${resp.code}")
        }
    }

    private class SliceRequestBody(
        private val file: File,
        private val offset: Long,
        private val length: Long,
    ) : RequestBody() {
        override fun contentType() = "application/octet-stream".toMediaType()
        override fun contentLength() = length
        override fun writeTo(sink: BufferedSink) {
            FileInputStream(file).use { input ->
                input.channel.position(offset)
                val buf = ByteArray(64 * 1024)
                var left = length
                while (left > 0) {
                    val want = minOf(buf.size.toLong(), left).toInt()
                    val n = input.read(buf, 0, want)
                    if (n < 0) break
                    sink.write(buf, 0, n)
                    left -= n
                }
            }
        }
    }

    /** 批量移动云端文件到指定目录（用于本地隐私相册移动分组后同步云端分类目录） */
    suspend fun moveFiles(fileIds: List<String>, toParentFileId: String): Unit = withContext(Dispatchers.IO) {
        if (fileIds.isEmpty()) return@withContext
        personalPost(
            "/file/batchMove",
            JSONObject().apply {
                put("fileIds", JSONArray(fileIds))
                put("toParentFileId", toParentFileId)
            },
        )
    }

    /** 批量删除云端文件（移到中移云盘回收站，可在中移云盘 App 回收站恢复） */
    suspend fun deleteFiles(fileIds: List<String>): Unit = withContext(Dispatchers.IO) {
        if (fileIds.isEmpty()) return@withContext
        personalPost(
            "/recyclebin/batchTrash",
            JSONObject().apply { put("fileIds", JSONArray(fileIds)) },
        )
    }

    // ---------------- 请求与签名 ----------------

    private fun personalPost(path: String, body: JSONObject, needData: Boolean = false): JSONObject? {
        ensurePersonalHost()
        val text = executeSigned(personalHost + path, body.toString(), personalHeaders())
        return parseResp(text, needData)
    }

    private fun ensurePersonalHost() {
        if (personalHost.isNotEmpty()) return
        val body = JSONObject().apply {
            put("userInfo", JSONObject().apply {
                put("userType", 1)
                put("accountType", 1)
                put("accountName", account)
            })
            put("modAddrType", 1)
        }.toString()
        val headers = commonHeaders() + mapOf(
            "Origin" to "https://yun.139.com",
            "Referer" to "https://yun.139.com/w/",
            "Inner-Hcy-Router-Https" to "1",
        )
        val text = executeSigned(ROUTE_URL, body, headers)
        val obj = runCatching { JSONObject(text) }.getOrElse {
            throw CloudException("中移云盘线路接口返回异常：${text.take(120)}")
        }
        if (!obj.optBoolean("success", false)) {
            val message = obj.optString("message")
            val code = obj.optString("code")
            Log.w(TAG, "中移云盘线路失败 code=$code message=$message body=${text.take(300)}")
            if (looksLikeAuthError(code, message)) throw AuthExpiredException(message.ifBlank { "中移云盘授权已失效" })
            throw CloudException(message.ifBlank { "获取中移云盘线路失败（$code）" }, code)
        }
        val list = obj.optJSONObject("data")?.optJSONArray("routePolicyList") ?: JSONArray()
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            if (item.optString("modName") == "personal") {
                val host = item.optString("httpsUrl").trimEnd('/')
                if (host.isNotEmpty()) {
                    personalHost = host
                    return
                }
            }
        }
        throw CloudException("未找到中移云盘个人云地址")
    }

    private fun commonHeaders(): Map<String, String> = linkedMapOf(
        "Accept" to "application/json, text/plain, */*",
        "Authorization" to "Basic $token",
        "Caller" to "web",
        "Cms-Device" to "default",
        "Mcloud-Channel" to "1000101",
        "Mcloud-Client" to "10701",
        "Mcloud-Version" to "7.14.0",
        "x-DeviceInfo" to "||9|7.14.0|chrome|120.0.0.0|||windows 10||zh-CN|||",
        "x-huawei-channelSrc" to "10000034",
        "x-inner-ntwk" to "2",
        "x-m4c-caller" to "PC",
        "x-m4c-src" to "10002",
        "x-SvcType" to "1",
    )

    private fun personalHeaders(): Map<String, String> = commonHeaders() + mapOf(
        "Mcloud-Route" to "001",
        "X-Yun-Api-Version" to "v1",
        "X-Yun-App-Channel" to "10000034",
        "X-Yun-Channel-Source" to "10000034",
        "X-Yun-Client-Info" to "||13|7.14.0|chrome|120.0.0.0|||windows 10||zh-CN|||dW5kZWZpbmVk||",
        "X-Yun-Module-Type" to "100",
        "X-Yun-Svc-Type" to "1",
    )

    private fun executeSigned(url: String, body: String, headers: Map<String, String>): String {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).apply {
            timeZone = TimeZone.getTimeZone("Asia/Shanghai")
        }.format(Date())
        val rand = randomStr(16)
        val sign = calSign(body, ts, rand)
        val builder = Request.Builder()
            .url(url)
            .post(body.toRequestBody(JSON_MEDIA))
        for ((k, v) in headers) builder.header(k, v)
        builder.header("Mcloud-Sign", "$ts,$rand,$sign")
        http.newCall(builder.build()).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (resp.code == 401 || resp.code == 403) {
                Log.w(TAG, "中移云盘请求 HTTP ${resp.code}: $url")
                throw AuthExpiredException("中移云盘授权已失效（HTTP ${resp.code}）")
            }
            if (!resp.isSuccessful) {
                Log.w(TAG, "中移云盘请求失败 HTTP ${resp.code}: $url body=${text.take(200)}")
                throw CloudException("中移云盘请求失败：HTTP ${resp.code}")
            }
            return text
        }
    }

    private fun parseResp(text: String, needData: Boolean): JSONObject? {
        val obj = runCatching { JSONObject(text) }.getOrElse {
            throw CloudException("中移云盘返回异常：${text.take(120)}")
        }
        if (!obj.optBoolean("success", false)) {
            val message = obj.optString("message")
            val code = obj.optString("code")
            Log.w(TAG, "中移云盘业务失败 code=$code message=$message body=${text.take(300)}")
            if (looksLikeAuthError(code, message)) throw AuthExpiredException(message.ifBlank { "中移云盘授权已失效" })
            throw CloudException(message.ifBlank { "中移云盘操作失败（$code）" }, code)
        }
        return if (needData) obj.optJSONObject("data") else null
    }

    private fun randomStr(len: Int): String {
        val chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        val sb = StringBuilder(len)
        repeat(len) { sb.append(chars[Random.nextInt(chars.length)]) }
        return sb.toString()
    }

    /** token 续期（授权解码后剩余不足 15 天时调用；接口同 AList refreshToken） */
    private fun refreshToken() {
        val decoded = String(java.util.Base64.getDecoder().decode(token), Charsets.UTF_8)
        val splits = decoded.split(":", limit = 3)
        if (splits.size < 3) return
        val oldToken = splits[2]
        val reqBody = "<root><token>$oldToken</token><account>${splits[1]}</account><clienttype>656</clienttype></root>"
        val req = Request.Builder()
            .url(REFRESH_URL)
            .post(reqBody.toRequestBody("application/xml".toMediaType()))
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val ret = Regex("<return>\\s*(.*?)\\s*</return>").find(text)?.groupValues?.get(1)
            val newToken = Regex("<token>\\s*(.*?)\\s*</token>").find(text)?.groupValues?.get(1)
            if (ret != "0" || newToken.isNullOrEmpty()) error("refresh failed: ${text.take(120)}")
            val newAuth = java.util.Base64.getEncoder().encodeToString(
                "${splits[0]}:${splits[1]}:$newToken".toByteArray(Charsets.UTF_8),
            )
            token = newAuth
            val expire = Cloud139Store.parseToken(newAuth)?.second ?: 0L
            onTokenRefreshed(newAuth, expire)
        }
    }

    companion object {
        private const val TAG = "CangTu"
        private const val ROUTE_URL = "https://user-njs.yun.139.com/user/route/qryRoutePolicy"
        private const val REFRESH_URL = "https://aas.caiyun.feixin.10086.cn:443/tellin/authTokenRefresh.do"
        private const val DEFAULT_PART_SIZE = 100L * 1024 * 1024
        const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        private const val REFRESH_BEFORE_MS = 15L * 24 * 60 * 60 * 1000
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        private val defaultHttp: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .build()

        /** 与 JS encodeURIComponent 一致的 UTF-8 百分号编码 */
        internal fun encodeURIComponent(s: String): String {
            val sb = StringBuilder()
            for (b in s.toByteArray(Charsets.UTF_8)) {
                val c = b.toInt() and 0xFF
                val ch = c.toChar()
                if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch in "-_.!~*'()") {
                    sb.append(ch)
                } else {
                    sb.append('%').append(String.format(Locale.ROOT, "%02X", c))
                }
            }
            return sb.toString()
        }

        /** 中移云盘请求签名：md5( md5(base64(sort(encodeURIComponent(body)))) + md5("ts:rand") ) 转大写 */
        fun calSign(body: String, ts: String, randStr: String): String {
            val encoded = encodeURIComponent(body)
            val sorted = encoded.toCharArray().sorted().joinToString("")
            val b64 = java.util.Base64.getEncoder().encodeToString(sorted.toByteArray(Charsets.UTF_8))
            val first = md5Hex(b64)
            val second = md5Hex("$ts:$randStr")
            return md5Hex(first + second).uppercase(Locale.ROOT)
        }

        private fun md5Hex(text: String): String =
            MessageDigest.getInstance("MD5")
                .digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { String.format(Locale.ROOT, "%02x", it) }
    }
}

/**
 * 判断中移云盘返回的业务错误是否属于授权/登录失效。
 * 注意不能直接做子串匹配数字：例如业务错误码 04010327（文件内容摘要值不匹配）里含有 "401"，
 * 会被误判成授权过期，导致上传中断并让用户以为授权失效。
 */
internal fun looksLikeAuthError(code: String, message: String): Boolean {
    val text = "$code $message".lowercase()
    if (listOf("登录", "授权", "认证", "token", "未登录", "unauth").any { text.contains(it) }) return true
    // 401/403 只作为独立数字（HTTP 状态码）出现时才算
    return Regex("""(?<!\d)(401|403)(?!\d)""").containsMatchIn(text)
}
