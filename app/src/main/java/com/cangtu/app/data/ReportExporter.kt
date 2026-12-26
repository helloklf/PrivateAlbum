package com.cangtu.app.data

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.util.Locale

/** 把全部分析结果导出为 CSV（带 BOM，Excel 可直接打开）到「下载/藏图/cangtu_report.csv」 */
object ReportExporter {

    private const val FILE_NAME = "cangtu_report.csv"
    private const val RELATIVE_DIR = "藏图"

    /** @return 给用户看的保存位置 */
    fun export(context: Context, photos: List<PhotoEntity>): String {
        val bytes = buildCsv(photos).toByteArray(Charsets.UTF_8)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            // 先删掉之前导出的同名旧文件
            try {
                resolver.delete(
                    collection,
                    "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} LIKE ?",
                    arrayOf(FILE_NAME, "%$RELATIVE_DIR%"),
                )
            } catch (_: Exception) {
            }
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, FILE_NAME)
                put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$RELATIVE_DIR")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(collection, values) ?: error("无法在下载目录创建文件")
            resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("无法写入导出文件")
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return "下载/$RELATIVE_DIR/$FILE_NAME"
        } else {
            val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, RELATIVE_DIR).apply { mkdirs() }
            val file = File(dir, FILE_NAME)
            file.writeBytes(bytes)
            return file.absolutePath
        }
    }

    private fun buildCsv(photos: List<PhotoEntity>): String = buildString {
        append('\uFEFF')
        append("mediaId,displayName,bucket,width,height,machineCategory,userLabel,effectiveCategory,")
        append("confidence,faceCount,animeScore,realScore,clipProbs,aspectRatio,sizeBytes,dateModified,reasons,error\n")
        photos.forEach { p ->
            val fields = listOf(
                p.mediaId.toString(),
                esc(p.displayName),
                esc(p.bucketName),
                p.width.toString(),
                p.height.toString(),
                p.machineCategory.label,
                p.userLabel?.let { PhotoCategory.fromKey(it).label } ?: "",
                p.effectiveCategory.label,
                String.format(Locale.US, "%.4f", p.confidence),
                p.faceCount.toString(),
                String.format(Locale.US, "%.4f", p.animeScore),
                String.format(Locale.US, "%.4f", p.realScore),
                esc(p.clipProbs),
                String.format(Locale.US, "%.4f", p.aspectRatio),
                p.size.toString(),
                p.dateModified.toString(),
                esc(p.reasons),
                esc(p.error),
            )
            append(fields.joinToString(","))
            append('\n')
        }
    }

    private fun esc(s: String?): String = "\"" + (s ?: "").replace("\"", "\"\"") + "\""
}
