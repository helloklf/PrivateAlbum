package com.cangtu.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.BitmapDrawable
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
import kotlinx.coroutines.CancellationException
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 网格缩略图数据：让 Coil 直接读取系统相册的缩略图缓存（ContentResolver.loadThumbnail），
 * 而不是把整张原图（4000×3000、HEIC…）拷到缓存文件再解码——快速滚动时省下大量 CPU 和 IO。
 * [attempt] 由界面在加载失败后递增，用来让 Coil 重新发起请求（否则同一个 data 会一直停在失败态）。
 */
data class MediaThumb(val uri: Uri, val sizePx: Int, val attempt: Int = 0)

/**
 * 给 [MediaThumb] 提供缓存 key，让 Coil 内存缓存生效：
 * 切分组或滚回已经看过的照片时直接复用解码好的缩略图，不用再走一遍 loadThumbnail。
 * [MediaThumb.attempt] 不参与 key，失败重试时仍然是同一张图。
 */
class MediaThumbKeyer : Keyer<MediaThumb> {
    override fun key(data: MediaThumb, options: Options): String =
        "mediathumb-${data.uri}-${data.sizePx}"
}

class MediaThumbFetcher(
    private val data: MediaThumb,
    private val options: Options,
) : Fetcher {

    override suspend fun fetch(): FetchResult {
        val resolver = options.context.contentResolver
        val bitmap = try {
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
        } ?: decodeScaled(resolver)
            ?: throw java.io.IOException("无法读取缩略图：${data.uri}")
        return DrawableResult(
            drawable = BitmapDrawable(options.context.resources, bitmap),
            isSampled = true,
            dataSource = DataSource.DISK,
        )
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
