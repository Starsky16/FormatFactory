package com.starksky16.formatfactory.data

import android.app.AppOpsManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Process
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileInputStream

/// SAF 副本导入的结果（原 Dart 侧 importTree 返回的 Map）。
data class ImportResult(val files: Int, val bytes: Long, val mirrorDir: String)

/// 原生存储能力（原 MainActivity 的 MethodChannel "storage" 通道，迁纯 Kotlin 后直接函数调用）：
///  - sdkInt / diagnose：系统版本与权限判定链路的权威来源
///  - pickOutputDir：改为 Compose 的 rememberLauncherForActivityResult(OpenDocumentTree) 后调用 persistTreePermission
///  - copyToTree / copyToDownloads / importTree：本地文件到用户可见位置的搬运
class StorageRepository(private val context: Context) {

    /// Android API level（Build.VERSION.SDK_INT 权威判定）。
    /// ⚠️ 不要拿 Dart 时代的 Platform.version 类比；Kotlin 这里直接用系统值。
    val sdkInt: Int
        get() = Build.VERSION.SDK_INT

    /// “所有文件访问”权威判定：Environment.isExternalStorageManager()。
    /// Android 11 以下无此权限模型，直接返回 true。
    fun isExternalStorageManager(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()

    /// 持久化 SAF 目录授权（选目录后调用）。
    fun persistTreePermission(uri: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (_: Exception) {
            // 个别 ROM 可能不区分读写 flag，忽略即可
        }
    }

    /// 权限诊断：把整条判定链路一次性导出（返回文本行列表），
    /// 供设置页一键复制、用户回贴定位 ROM 魔改问题。
    fun diagnose(): List<String> = buildList {
        add("sdkInt=${Build.VERSION.SDK_INT}")
        fun perm(name: String) {
            val granted = context.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED
            add("checkSelfPermission[$name]=${if (granted) "GRANTED" else "DENIED"}")
        }
        perm(android.Manifest.permission.READ_EXTERNAL_STORAGE)
        perm(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            add("isExternalStorageManager=${Environment.isExternalStorageManager()}")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            add("isExternalStorageLegacy=${Environment.isExternalStorageLegacy()}")
        }
        // AppOps 层（华为系 ROM 有在此造假/漏登记的历史）。
        // ⚠️ 必须接 Throwable：checkOpNoThrow(String,…) 是 API 29+ 重载，
        // Android 9 上调用抛 NoSuchMethodError（Error 不是 Exception），
        // 若只接 Exception 会把整个诊断带崩（实测教训）。
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val uid = Process.myUid()
        val packageName = context.packageName
        fun op(modeOf: (AppOpsManager) -> Any?, label: String) {
            try {
                add("$label=${modeOf(appOps)}")
            } catch (e: Throwable) {
                add("$label=异常:${e.javaClass.simpleName}:${e.message}")
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            op(
                {
                    it.checkOpNoThrow(
                        AppOpsManager.OPSTR_READ_EXTERNAL_STORAGE, uid, packageName
                    )
                },
                "appops.read",
            )
        } else {
            // Android 9：字符串版不存在，走 int 版（公开 API，反射调用）
            op(
                {
                    val m = appOps.javaClass.getMethod(
                        "checkOpNoThrow",
                        Int::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType,
                        String::class.java,
                    )
                    m.invoke(appOps, 43, uid, packageName) // 43 = OP_READ_EXTERNAL_STORAGE
                },
                "appops.read(int)",
            )
        }
        // 文件系统实测：根目录 / 下载目录 / 应用专属目录
        fun probe(path: String) {
            val f = File(path)
            add("probe[$path] exists=${f.exists()} canRead=${f.canRead()}")
            try {
                val n = f.listFiles()?.size ?: -1
                add("  list=$n")
            } catch (e: Exception) {
                add("  list异常=${e.javaClass.simpleName}:${e.message}")
            }
        }
        probe("/storage/emulated/0/")
        probe("/storage/emulated/0/Download")
        probe(context.getExternalFilesDir(null)?.absolutePath ?: "/data/unknown")
    }

    /// 把 [srcPath] 文件复制到 [treeUri] 目录下，命名为 [fileName]；返回目标的 content uri，失败返回 null。
    fun copyToTree(treeUri: String, fileName: String, srcPath: String): String? {
        return try {
            val dir = DocumentFile.fromTreeUri(context, treeUri.toUri())
                ?: throw IllegalStateException("所选目录已不可访问，请重新选择")
            var target: DocumentFile? = dir.findFile(fileName)
            if (target == null) {
                target = dir.createFile("application/octet-stream", fileName)
                    ?: throw IllegalStateException("无法在所选目录创建文件")
            }
            val out = context.contentResolver.openOutputStream(target.uri)
                ?: throw IllegalStateException("无法打开输出流")
            out.use { os ->
                FileInputStream(File(srcPath)).use { ins -> ins.copyTo(os) }
            }
            target.uri.toString()
        } catch (_: Exception) {
            null
        }
    }

    /// B站缓存 SAF 副本导入：把用户选择的 treeUri 目录整树复制到本地 destDir（镜像）。
    /// 重新导入会先清掉旧镜像；返回 null 表示失败。
    fun importTree(treeUri: String, destDir: String): ImportResult? {
        return try {
            val root = DocumentFile.fromTreeUri(context, treeUri.toUri())
                ?: throw IllegalStateException("所选目录已不可访问，请重新选择")
            val dest = File(destDir)
            if (dest.exists()) dest.deleteRecursively()
            if (!dest.mkdirs()) throw IllegalStateException("无法创建工作目录")
            var files = 0
            var bytes = 0L
            fun walk(src: DocumentFile, rel: String) {
                val outDir = File(dest, rel)
                if (!outDir.exists() && !outDir.mkdirs()) {
                    throw IllegalStateException("无法创建目录：${outDir.path}")
                }
                for (child in src.listFiles()) {
                    val name = child.name ?: continue
                    if (child.isDirectory) {
                        walk(child, if (rel.isEmpty()) name else "$rel/$name")
                    } else {
                        val out = File(outDir, name)
                        context.contentResolver.openInputStream(child.uri)?.use { ins ->
                            out.outputStream().use { os -> ins.copyTo(os) }
                        } ?: throw IllegalStateException("无法读取文件：$name")
                        files++
                        bytes += out.length()
                    }
                }
            }
            walk(root, "")
            ImportResult(files, bytes, dest.absolutePath)
        } catch (_: Exception) {
            null
        }
    }

    /// 把 [srcPath] 文件导入系统“下载”目录下的 [relativeDir]（如 `Download/FormatExport/video`）。
    /// 走 MediaStore，因此在 Android 10+ 上不需要任何存储权限；返回目标 content uri，失败返回 null。
    fun copyToDownloads(relativeDir: String, fileName: String, srcPath: String): String? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                copyIntoDownloadsQ(relativeDir, fileName, srcPath)
            } else {
                copyIntoDownloadsLegacy(relativeDir, fileName, srcPath)
            }
        } catch (_: Exception) {
            null
        }
    }

    /// Android 10+：MediaStore.Downloads + RELATIVE_PATH，不需要任何存储权限。
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun copyIntoDownloadsQ(relativeDir: String, fileName: String, srcPath: String): String {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeOf(fileName))
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = context.contentResolver.insert(collection, values)
            ?: throw IllegalStateException("无法在系统下载目录创建文件")
        try {
            writeFileInto(uri, srcPath)
            // 写完再取消 pending，避免文件管理器读到半截文件；
            // 取消 pending 失败就把条目删掉，否则会留下一个永远看不见的 pending 文件
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            if (context.contentResolver.update(uri, done, null, null) <= 0) {
                throw IllegalStateException("无法提交文件到系统下载目录")
            }
        } catch (e: Exception) {
            context.contentResolver.delete(uri, null, null) // 失败不留空壳/半截文件
            throw e
        }
        return uri.toString()
    }

    /// Android 9 及以下：MediaStore.Files + DATA 绝对路径（仍需经典存储权限）。
    @Suppress("DEPRECATION")
    private fun copyIntoDownloadsLegacy(relativeDir: String, fileName: String, srcPath: String): String {
        val dir = File(Environment.getExternalStorageDirectory(), relativeDir)
        if (!dir.exists() && !dir.mkdirs()) {
            throw IllegalStateException("无法创建目录：${dir.path}")
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeOf(fileName))
            put(MediaStore.MediaColumns.DATA, File(dir, fileName).path)
        }
        val uri = context.contentResolver.insert(MediaStore.Files.getContentUri("external"), values)
            ?: throw IllegalStateException("无法在系统下载目录创建文件（可能没有存储权限）")
        try {
            writeFileInto(uri, srcPath)
        } catch (e: Exception) {
            context.contentResolver.delete(uri, null, null)
            throw e
        }
        return uri.toString()
    }

    private fun writeFileInto(uri: Uri, srcPath: String) {
        val out = context.contentResolver.openOutputStream(uri)
            ?: throw IllegalStateException("无法打开输出流")
        out.use { os ->
            FileInputStream(File(srcPath)).use { ins -> ins.copyTo(os) }
        }
    }

    private fun mimeOf(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }
}
