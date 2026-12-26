package com.cangtu.app.ui

import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.util.Size
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.request.Options

/**
 * 网格缩略图数据：让 Coil 直接读取系统相册的缩略图缓存（ContentResolver.loadThumbnail），
 * 而不是把整张原图（4000×3000、HEIC…）拷到缓存文件再解码——快速滚动时省下大量 CPU 和 IO。
 */
data class MediaThumb(val uri: Uri, val sizePx: Int)

class MediaThumbFetcher(
    private val data: MediaThumb,
    private val options: Options,
) : Fetcher {

    override suspend fun fetch(): FetchResult {
        val bitmap = options.context.contentResolver.loadThumbnail(
            data.uri,
            Size(data.sizePx, data.sizePx),
            null,
        )
        return DrawableResult(
            drawable = BitmapDrawable(options.context.resources, bitmap),
            isSampled = true,
            dataSource = DataSource.DISK,
        )
    }

    class Factory : Fetcher.Factory<MediaThumb> {
        override fun create(data: MediaThumb, options: Options, imageLoader: ImageLoader): Fetcher? {
            // loadThumbnail 是 Android 10 (API 29) 起才有的接口，更低版本回退到 Coil 默认解码
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
            return MediaThumbFetcher(data, options)
        }
    }
}
