package com.starksky16.formatfactory.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

/// SAF 文档选择后的本地化助手：把 content:// 复制进应用缓存再交给 FFmpeg。
/// 行为对应 Flutter 版 file_picker 的做法（选择器会先把文件复制到缓存再给路径）。
object UriFileHelper {
    data class PickedFile(val path: String, val name: String, val sizeBytes: Int)

    fun copyToCache(context: Context, uri: Uri): PickedFile? {
        return try {
            val resolver = context.contentResolver
            val name = (queryDisplayName(resolver, uri) ?: uri.lastPathSegment ?: "file")
                .substringAfterLast('/')
            val dir = File(context.cacheDir, "picked").apply { mkdirs() }
            val target = File(dir, "${System.currentTimeMillis()}_$name")
            resolver.openInputStream(uri)?.use { ins ->
                target.outputStream().use { os -> ins.copyTo(os) }
            } ?: return null
            PickedFile(target.absolutePath, name, target.length().toInt())
        } catch (_: Exception) {
            null
        }
    }

    private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? {
        var result: String? = null
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (i >= 0) result = c.getString(i)
            }
        }
        return result
    }

    /// 路径/文件名的扩展名（小写；无点返回空串）。
    fun extensionOf(path: String): String {
        val dot = path.lastIndexOf('.')
        val slash = path.lastIndexOf('/')
        if (dot < 0 || dot < slash) return ""
        return path.substring(dot + 1).lowercase()
    }
}

/// 分享文件（替代 share_plus 插件）。
object ShareHelper {
    /// 分享 [path] 指向的文件；成功返回 true，失败返回 false（调用方负责提示）。
    ///
    /// FileProvider 只覆盖 cache/files/external-files 与公共存储（见 file_paths.xml）；
    /// 遇到其它路径（如 SD 卡、外置存储卷）时先复制一份到 cache 再分享，避免静默失败。
    fun shareFile(context: Context, path: String, mime: String = "*/*"): Boolean {
        try {
            val file = File(path)
            val uri = try {
                fileProviderUri(context, file)
            } catch (_: IllegalArgumentException) {
                // 不在 FileProvider 声明的根下的路径：复制到 cache 再分享
                val shareDir = File(context.cacheDir, "share").apply { mkdirs() }
                val copy = File(shareDir, "share_${System.currentTimeMillis()}_${file.name}")
                file.copyTo(copy, overwrite = true)
                fileProviderUri(context, copy)
            }
            return sendShare(context, uri, mime)
        } catch (_: Exception) {
            return false
        }
    }

    private fun fileProviderUri(context: Context, file: File): android.net.Uri =
        androidx.core.content.FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )

    private fun sendShare(context: Context, uri: android.net.Uri, mime: String): Boolean {
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = mime
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = android.content.Intent.createChooser(intent, "分享文件").apply {
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
        return true
    }
}
