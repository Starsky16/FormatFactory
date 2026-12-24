package com.starksky16.formatfactory.data

import android.content.Context
import com.starksky16.formatfactory.domain.MediaKind
import java.io.File

/// 一次输出的落点解析结果：FFmpeg / 解锁器实际写入 [dir]；
/// [safTreeUri] / [mediaStoreDir] 非空表示转换完成后需要把产物搬运出去。
data class OutputTarget(
    val dir: File,
    val safTreeUri: String? = null,
    val mediaStoreDir: String? = null,
    /// 非空 = 需要提示用户的降级说明（如自选目录不可写、已退回应用专属目录）。
    val warning: String? = null,
)

/// 一次输出的完整计划：写哪个文件 + 结束后怎么搬运。
data class OutputPlan(
    val path: String,
    val safTreeUri: String? = null,
    val mediaStoreDir: String? = null,
    val warning: String? = null,
) {
    val needsExport: Boolean
        get() = safTreeUri != null || mediaStoreDir != null
}

/// [FileStore.clearWorkspace] 的结果：释放的字节数与删不掉的路径列表。
data class ClearResult(val released: Long, val failed: List<String>)

// ---------- 与 Android Context 解耦的纯逻辑（便于 JVM 单测） ----------

/// MediaStore 导入用的相对路径：`Download/FormatExport/<类别>`。
fun mediaStoreDirForKind(kind: MediaKind): String =
    "Download/${FileStore.publicDirName}/${kind.dirName}"

/// Android 10（API 29）是权限死角：默认目录必须跳过直写，直接走 MediaStore 导入。
///  - WRITE_EXTERNAL_STORAGE 因 maxSdkVersion="28" 在 29 上拿不到；
///  - MANAGE_EXTERNAL_STORAGE（"所有文件访问"）要 30+ 才生效。
fun isPublicWriteBlockedSdk(sdkInt: Int): Boolean = sdkInt == 29

/// 确保 [dir] 存在并且真的能写；能写返回 true。
///
/// 只调 mkdirs 不够：目录已存在但不可写时（只读存储卡、系统受限目录、
/// 拿了权限又被回收等）mkdirs 不会报错，问题会拖到 FFmpeg / 原生解密器
/// 阶段才以权限错误暴露。所以这里写一个探针文件验证，写完立刻删掉。
///
/// 探针必须与真实产物等价：写非空内容、文件名带真实媒体扩展名
///（见 [FileStore.probeFileName]），否则会被 FUSE 的"媒体/非媒体"分支差异误导。
///
/// [verified] 是本进程内已验证过可写的目录集合（缓存）。
fun ensureWritableDir(dir: File, verified: MutableSet<String>): Boolean {
    if (verified.contains(dir.path)) return true
    val probe = File(dir, FileStore.probeFileName)
    return try {
        if (!dir.exists() && !dir.mkdirs()) {
            throw IllegalStateException("无法创建目录：${dir.path}")
        }
        probe.writeText("formatfactory-write-probe")
        if (probe.exists()) probe.delete()
        verified.add(dir.path)
        true
    } catch (_: Exception) {
        // 尽力清掉探针，别在用户目录里留垃圾
        try {
            if (probe.exists()) probe.delete()
        } catch (_: Exception) {
        }
        false
    }
}

/// 在 [root] 下尝试拿到可直接写入的 `Download/FormatExport/<类别>`；拿不到返回 null。
///
/// 必须实测可写：目录可能早就被 MediaStore 导入时建好了，于是"存在"却
/// 写不进去（Android 10 拿不到 WRITE_EXTERNAL_STORAGE、Android 11+ 没有
/// "所有文件访问"）。只看 exists 会漏判。
fun publicDirInRoot(root: File, kind: MediaKind, verified: MutableSet<String>): File? {
    val dir = File(root, "Download/${FileStore.publicDirName}/${kind.dirName}")
    return if (ensureWritableDir(dir, verified)) dir else null
}

/// 在 [dir] 里生成输出路径：优先沿用原文件名（只换扩展名）；
/// 目标文件已存在（或在 [claimed] 批内集合里）时追加 `_2`、`_3`… 序号，
/// 绝不覆盖已有文件。命中后会把路径回填进 [claimed]。
fun pathInDir(
    dir: File,
    inputName: String,
    presetExtension: String,
    claimed: MutableSet<String>? = null,
): String {
    val dot = inputName.lastIndexOf('.')
    val base = if (dot > 0) inputName.substring(0, dot) else inputName
    var candidate = "$base.$presetExtension"
    var n = 2
    while (true) {
        val path = File(dir, candidate).path
        if ((claimed == null || !claimed.contains(path)) && !File(path).exists()) {
            claimed?.add(path)
            return path
        }
        candidate = "${base}_$n.$presetExtension"
        n++
    }
}

/// 输出目录与文件命名工具（原 Dart FileStore，单例改为依赖注入的实例）。
///
/// 三种输出位置（设置页"输出位置"可选）：
///  1. 默认目录（[AppSettings.TARGET_DEFAULT]）：
///     手机 `Download/FormatExport/<类别>/`，文件管理器里直接可见。
///     - 有存储权限（Android 10 及以下为经典存储权限，11+ 为"所有文件访问"）→ 直接写入；
///     - 没有权限 → 先写内部工作区，成功后由 MediaStore 导入系统下载目录。
///  2. 应用专属目录（[AppSettings.TARGET_APP]）：
///     `Android/data/<包名>/files/FormatFactory/<类别>/`，免权限，卸载即删。
///  3. 自定义目录：
///     - SAF `content://…` uri（系统目录选择器）→ 先写工作区再复制进去；
///     - 绝对路径（内建文件浏览器选的）→ 直接写 `<根>/<类别>`。
class FileStore(
    private val context: Context,
    private val storage: StorageRepository,
    private val permission: ManagePermission,
) {

    /// 本进程内已验证过可写的目录（避免每个文件都写一次探针）。
    private val verifiedWritable = mutableSetOf<String>()

    companion object {
        /// 公共输出根目录名（位于手机 Download 下）。
        const val publicDirName = "FormatExport"

        /// 可写性探针文件名（写在用户的输出目录里，随即删除）。
        ///
        /// 必须带真实媒体扩展名且非隐藏：Android 10 的 FUSE 对"媒体文件"与
        /// "非媒体文件（点文件 / 无媒体扩展名）"的可写判定不同，隐藏点文件会被误判
        /// 成可写，导致原生端真正写 `.mp3` 时才以 `open failed: EACCES` 失败。
        const val probeFileName = "formatfactory_write_test.mp3"
    }

    /// MediaStore 导入用的相对路径：`Download/FormatExport/<类别>`。
    fun mediaStoreDirFor(kind: MediaKind): String = mediaStoreDirForKind(kind)

    /// 应用专属输出目录。
    fun appOutputDir(kind: MediaKind): File {
        val base = context.getExternalFilesDir(null)
            ?: throw IllegalStateException("无法获取应用外部存储目录")
        val dir = File(base, "FormatFactory/${kind.dirName}")
        if (!dir.exists() && !dir.mkdirs()) {
            throw IllegalStateException("无法创建应用专属输出目录：${dir.path}")
        }
        return dir
    }

    /// 内部工作区：需要"先写这里、再搬运"时使用（SAF 目录 / 系统下载目录兜底）。
    /// 原 Dart 的 getApplicationSupportDirectory 在 Android 上即 context.filesDir。
    fun workDir(kind: MediaKind): File {
        val dir = File(context.filesDir, "FormatFactory_work/${kind.dirName}")
        if (!dir.exists() && !dir.mkdirs()) {
            throw IllegalStateException("无法创建工作目录：${dir.path}")
        }
        return dir
    }

    /// 内部工作区根目录（`FormatFactory_work`），不自动创建。
    fun workspaceRoot(): File = File(context.filesDir, "FormatFactory_work")

    /// 清理内部工作区：统计 `FormatFactory_work` 占用字节数，整目录删除后重建空骨架。
    ///
    /// 返回释放的字节数与删不掉的路径列表（[ClearResult.failed] 非空表示部分子项残留）。
    /// 只动本函数管理的目录，**不碰**用户所选 SAF 目录、Download 侧成品，也不动
    /// 应用专属输出目录（`FormatFactory/<类别>`，那是用户可选的成品落点）。
    fun clearWorkspace(): ClearResult {
        val root = workspaceRoot()
        // 目录被删后，缓存里的"可写"判定失真，按前缀失效
        verifiedWritable.removeAll { p ->
            p == root.path || p.startsWith("${root.path}${File.separator}")
        }
        if (!root.exists()) return ClearResult(released = 0, failed = emptyList())
        val released = dirBytes(root)
        val failed = mutableListOf<String>()
        val deleted = try {
            root.deleteRecursively()
        } catch (_: Exception) {
            false
        }
        if (!deleted && root.exists()) {
            // 整目录删失败：逐子项兜底，别让个别残留挡住其余清理
            try {
                root.listFiles()?.forEach { e ->
                    val ok = try {
                        e.deleteRecursively()
                    } catch (_: Exception) {
                        false
                    }
                    if (!ok) failed.add(e.absolutePath)
                }
            } catch (_: Exception) {
            }
        }
        try {
            root.mkdirs()
        } catch (_: Exception) {
        }
        return ClearResult(released = released, failed = failed)
    }

    /// 递归统计目录内所有文件字节数（失败项按 0 计）。
    private fun dirBytes(root: File): Long {
        var total = 0L
        try {
            root.walkTopDown().forEach { e ->
                if (e.isFile) {
                    try {
                        total += e.length()
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (_: Exception) {
        }
        return total
    }

    /// 解析某个设置项对应的输出目标（实际写入目录 + 搬运方式）。
    fun resolve(kind: MediaKind, target: String): OutputTarget {
        if (target == AppSettings.TARGET_APP) {
            return OutputTarget(dir = appOutputDir(kind))
        }
        if (target == AppSettings.TARGET_DEFAULT) {
            return resolveDefault(kind)
        }
        if (target.startsWith("content://")) {
            // SAF 目录：FFmpeg 写不进 content uri，先落内部工作区
            return OutputTarget(dir = workDir(kind), safTreeUri = target)
        }
        // 内建文件浏览器选的绝对路径：直接写 <根>/<类别>
        val dir = File(target, kind.dirName)
        if (ensureWritable(dir)) return OutputTarget(dir = dir)
        // 没有写权限（如未开启"所有文件访问"）：退回应用专属目录，别让任务白跑
        return OutputTarget(
            dir = appOutputDir(kind),
            warning = "无法写入所选目录 $target，本次已改存到应用专属目录",
        )
    }

    /// 确保 [dir] 存在并且真的能写；能写返回 true（带进程内缓存）。
    fun ensureWritable(dir: File): Boolean = ensureWritableDir(dir, verifiedWritable)

    /// 生成一次输出的完整计划（输出文件路径 + 收尾搬运方式）。
    ///
    /// [claimed] 用于同批任务的批内去重：一批里多个同名文件入队时路径是
    /// 一次性生成的，只查磁盘会让第二个同名文件拿到同一路径。
    fun plan(
        kind: MediaKind,
        inputName: String,
        presetExtension: String,
        target: String,
        claimed: MutableSet<String> = mutableSetOf(),
    ): OutputPlan {
        val out = resolve(kind, target)
        return OutputPlan(
            path = pathIn(out.dir, inputName, presetExtension, claimed),
            safTreeUri = out.safTreeUri,
            mediaStoreDir = out.mediaStoreDir,
            warning = out.warning,
        )
    }

    /// 在 [dir] 里生成输出路径：优先沿用原文件名，重名加序号，不覆盖已有文件。
    fun pathIn(
        dir: File,
        inputName: String,
        presetExtension: String,
        claimed: MutableSet<String>? = null,
    ): String = pathInDir(dir, inputName, presetExtension, claimed)

    /// Android 10（API 29）是权限死角，默认目录必须跳过直写、直接走 MediaStore 导入。
    fun isPublicWriteBlocked(sdkInt: Int): Boolean = isPublicWriteBlockedSdk(sdkInt)

    /// 默认目录：能直写就直写，否则走"内部工作区 + MediaStore 导入"。
    private fun resolveDefault(kind: MediaKind): OutputTarget {
        if (isPublicWriteBlocked(storage.sdkInt)) {
            return OutputTarget(
                dir = workDir(kind),
                mediaStoreDir = mediaStoreDirFor(kind),
            )
        }
        // Android 10 及以下（≤28）直写公共 Download 需要经典存储权限（11+ 走 MediaStore，不需要）。
        // 这里只判定不请求，拿不到就交给 MediaStore 兜底（请求由 UI 层负责）。
        permission.ensureLegacyStorageForPublicOutput()
        val direct = publicDir(kind)
        if (direct != null) return OutputTarget(dir = direct)
        return OutputTarget(
            dir = workDir(kind),
            mediaStoreDir = mediaStoreDirFor(kind),
        )
    }

    /// 尝试拿到可直接写入的 `Download/FormatExport/<类别>`；拿不到返回 null。
    fun publicDir(kind: MediaKind): File? {
        val root = primaryExternalRoot() ?: return null
        return publicDirIn(root, kind)
    }

    /// [publicDir] 的实际判定（[root] 为主存储根，测试可直接注入）。
    fun publicDirIn(root: File, kind: MediaKind): File? =
        publicDirInRoot(root, kind, verifiedWritable)

    /// 默认输出目录的可读描述（设置页展示用，不触发权限申请）。
    fun publicDirText(kind: MediaKind): String {
        val root = primaryExternalRoot()
        val base = "${root?.path ?: "/storage/emulated/0"}/Download/$publicDirName"
        return "$base/${kind.dirName}"
    }

    /// 应用专属输出目录的可读描述（设置页展示用）。
    fun appOutputDirText(): String {
        val base = context.getExternalFilesDir(null)?.path
            ?: "/storage/emulated/0/Android/data/${context.packageName}/files"
        return "$base/FormatFactory"
    }

    /// 手机主存储根目录（`/storage/emulated/0`）。
    /// 由应用专属目录 `/storage/emulated/0/Android/data/<包名>/files` 反推。
    fun primaryExternalRoot(): File? {
        val base = context.getExternalFilesDir(null) ?: return null
        val i = base.path.indexOf("/Android/")
        if (i > 0) return File(base.path.substring(0, i))
        return base.parentFile // 非标准环境（桌面 / 测试）兜底
    }

    /// 从文件系统元数据拿文件大小（字节）。
    fun fileBytes(path: String): Long {
        return try {
            File(path).length()
        } catch (_: Exception) {
            0L
        }
    }
}
