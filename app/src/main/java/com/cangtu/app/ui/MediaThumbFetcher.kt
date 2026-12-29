package com.cangtu.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.BitmapDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Log
import android.util.Size
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.key.Keyer
import coil.request.Options
import com.cangtu.app.data.ImageObfuscator
import kotlinx.coroutines.CancellationException
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 网格缩略图数据：让 Coil 直接读取系统相册的缩略图缓存（ContentResolver.loadThumbnail），
 * 而不是把整张原图（4000×3000、HEIC…）拷到缓存文件再解码——快速滚动时省下大量 CPU 和 IO。
 * [attempt] 由界面在加载失败后递增，用来让 Coil 重新发起请求（否则同一个 data 会一直停在失败态）。
 * [deobfuscate] 为 true 时表示这是扫描阶段识别出的混淆图，需要先像素逆置换再缩成缩略图。
 */
data class MediaThumb(val uri: Uri, val sizePx: Int, val attempt: Int = 0, val deobfuscate: Boolean = false)

/**
 * 给 [MediaThumb] 提供缓存 key，让 Coil 内存缓存生效：
 * 切分组或滚回已经看过的照片时直接复用解码好的缩略图，不用再走一遍 loadThumbnail。
 * [MediaThumb.attempt] 不参与 key，失败重试时仍然是同一张图；解混淆缩略图和原缩略图分开缓存。
 */
class MediaThumbKeyer : Keyer<MediaThumb> {
    override fun key(data: MediaThumb, options: Options): String =
        "mediathumb-${data.uri}-${data.sizePx}" + if (data.deobfuscate) "-deob" else ""
}

class MediaThumbFetcher(
    private val data: MediaThumb,
    private val options: Options,
) : Fetcher {

    override suspend fun fetch(): FetchResult {
        val resolver = options.context.contentResolver
        val bitmap = if (data.deobfuscate) {
            loadDeobfuscatedThumbnail(resolver) ?: loadSystemThumbnail(resolver)
        } else {
            loadSystemThumbnail(resolver)
        }
        return DrawableResult(
            drawable = BitmapDrawable(options.context.resources, bitmap),
            isSampled = true,
            dataSource = DataSource.DISK,
        )
    }

    /** 系统相册缩略图；失败时用原图按目标尺寸降级解码 */
    private suspend fun loadSystemThumbnail(resolver: android.content.ContentResolver): Bitmap {
        return try {
            resolver.loadThumbnail(
                data.uri,
                Size(data.sizePx, data.sizePx),
                null,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "loadThumbnail 失败，降级解码原图：${data.uri}", e)
            null
        } ?: loadVideoFrame()
            ?: decodeScaled(resolver)
            ?: throw java.io.IOException("无法读取缩略图：${data.uri}")
    }

    /** 视频封面兜底：部分机型/编码 loadThumbnail 取不到视频缩略图时，用 MediaMetadataRetriever 解首帧 */
    private fun loadVideoFrame(): Bitmap? {
        if (!data.uri.path.orEmpty().contains("/video/")) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(options.context, data.uri)
            val frame = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return null
            scaleToMaxSide(frame, data.sizePx)
        } catch (e: Throwable) {
            Log.w(TAG, "视频首帧提取失败：${data.uri}", e)
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * 混淆图缩略图：系统缩略图已经是打乱后的像素，必须按原始尺寸取完整像素做逆置换再缩小。
     * 结果会写到 cacheDir/obfuscated_thumbs 复用，避免每次滚动/重进都全尺寸解码。
     * 任何一步失败返回 null，界面退回显示未解混淆的系统缩略图。
     */
    private fun loadDeobfuscatedThumbnail(resolver: android.content.ContentResolver): Bitmap? {
        val cacheDir = File(options.context.cacheDir, "obfuscated_thumbs").apply { mkdirs() }
        val cacheName = "thumb_${data.uri.lastPathSegment ?: data.uri.toString().hashCode()}_${data.sizePx}.jpg"
        val cacheFile = File(cacheDir, cacheName)
        if (cacheFile.exists() && cacheFile.length() > 0) {
            runCatching { BitmapFactory.decodeFile(cacheFile.absolutePath) }.getOrNull()?.let { return it }
        }
        val source = runCatching {
            ImageObfuscator.decodeBitmap { resolver.openInputStream(data.uri) }
        }.getOrNull() ?: return null
        var restored: Bitmap? = null
        try {
            restored = runCatching { ImageObfuscator.transformBitmap(source, decode = true) }.getOrNull()
                ?: return null
            val scaled = scaleToMaxSide(restored, data.sizePx)
            restored = null // 已被 scaleToMaxSide 回收或作为返回值，不再由这里回收
            runCatching {
                cacheFile.outputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            }
            return scaled
        } catch (e: Throwable) {
            Log.w(TAG, "生成解混淆缩略图失败：${data.uri}", e)
            return null
        } finally {
            source.recycle()
            restored?.recycle()
        }
    }

    /** 等比缩放到长边不超过 maxSide；若发生缩放会回收传入的位图 */
    private fun scaleToMaxSide(source: Bitmap, maxSide: Int): Bitmap {
        val w = source.width
        val h = source.height
        val longest = max(w, h)
        if (longest <= maxSide) return source
        val scale = maxSide.toFloat() / longest
        val scaled = Bitmap.createScaledBitmap(
            source,
            max(1, (w * scale).roundToInt()),
            max(1, (h * scale).roundToInt()),
            true,
        )
        if (scaled !== source) source.recycle()
        return scaled
    }

    /** loadThumbnail 失败时的兜底：直接按目标尺寸解码原图（ImageDecoder 支持方向/HEIC，失败再试 BitmapFactory） */
    private fun decodeScaled(resolver: android.content.ContentResolver): Bitmap? {
        try {
            val source = ImageDecoder.createSource(resolver, data.uri)
            val bmp = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width
                val h = info.size.height
                val longest = max(w, h)
                if (longest > data.sizePx && longest > 0) {
                    val scale = data.sizePx.toFloat() / longest
                    decoder.setTargetSize(
                        max(1, (w * scale).roundToInt()),
                        max(1, (h * scale).roundToInt()),
                    )
                }
            }
            if (bmp != null) return bmp
        } catch (e: Throwable) {
            Log.w(TAG, "ImageDecoder 降级解码失败：${data.uri}", e)
        }
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(data.uri)?.use { input ->
                BitmapFactory.decodeStream(input, null, bounds)
            }
            val longest = max(bounds.outWidth, bounds.outHeight)
            if (longest <= 0) return null
            var sample = 1
            while (longest / (sample * 2) >= data.sizePx) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            return resolver.openInputStream(data.uri)?.use { input ->
                BitmapFactory.decodeStream(input, null, opts)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "BitmapFactory 降级解码失败：${data.uri}", e)
            return null
        }
    }

    class Factory : Fetcher.Factory<MediaThumb> {
        override fun create(data: MediaThumb, options: Options, imageLoader: ImageLoader): Fetcher? {
            // loadThumbnail 是 Android 10 (API 29) 起才有的接口，更低版本回退到 Coil 默认解码
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
            return MediaThumbFetcher(data, options)
        }
    }

    private companion object {
        const val TAG = "CangTu"
    }
}
