@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.starksky16.formatfactory.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.starksky16.formatfactory.data.AppPrefs
import com.starksky16.formatfactory.data.AppSettings
import com.starksky16.formatfactory.data.FileStore
import com.starksky16.formatfactory.data.ManagePermission
import com.starksky16.formatfactory.data.StorageRepository
import com.starksky16.formatfactory.domain.MediaKind
import com.starksky16.formatfactory.domain.formatBytes
import com.starksky16.formatfactory.service.TaskQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

/// 成功状态绿色（与 Dart 版 const Color(0xFF2E7D32) 一致）。
private val SuccessColor = Color(0xFF2E7D32)

/// 开源许可与致谢正文（原 Dart 版列出的是 Flutter 侧依赖，这里换成 Kotlin/Android 侧实际依赖）。
private const val LICENSE_TEXT = """本项目以 GPL-3.0 开源（仓库见 README）。

使用的开源组件：
· Jetpack Compose（Material 3）/ AndroidX
· FFmpeg（内置 full-gpl 版，含 x264/x265 等）
· ffmpeg-kit-full-gpl（FFmpegKit 活跃维护 fork）
· Koin / AndroidX SQLite / DocumentFile
· kotlinx-coroutines

脱壳算法参考（均 MIT）：
· taurusxin/ncmdump（网易云 .ncm）
· LingBrian/ncm2mp3-js（QQ 音乐 .qmc/.mflac）
· onavcn/kugou-audio-unlock（酷狗 .kgm/.kgma/.vpr）

说明：音乐脱壳仅建议用于本人拥有合法使用权的本地文件。"""

/// 设置页：输出位置 + 读取文件方式（原 Dart `settings_page.dart` 的逐条移植）。
///
/// 外壳（AppBar / 底部导航）由 HomeShell 提供，这里只画内容。
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsPage(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val appPrefs: AppPrefs = koinInject()
    val fileStore: FileStore = koinInject()
    val storage: StorageRepository = koinInject()
    val managePermission: ManagePermission = koinInject()
    val taskQueue: TaskQueue = koinInject()

    val settings by appPrefs.settings.collectAsState()
    val tasks by taskQueue.tasks.collectAsState()
    val busy = tasks.any { !it.status.isFinished }

    val scheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography

    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    fun showSnack(text: String) {
        scope.launch { snackbarHostState.showSnackbar(text) }
    }

    // "文件管理权限"当前授权状态（null = 尚未检测）
    var manageGranted by remember { mutableStateOf<Boolean?>(null) }

    // 权限判定与 Dart 一致：Android 11+ 信平台 API（isGranted），低版本以实测可读为准
    fun currentGranted(): Boolean =
        if (managePermission.isAndroid11Plus) managePermission.isGranted()
        else managePermission.canReadSharedStorage()

    // 页面出现时检测一次权限
    LaunchedEffect(Unit) {
        manageGranted = currentGranted()
    }

    // 请求“所有文件访问 / 存储”权限（ActivityResult 路径，替代 permission_handler）
    val requestStoragePermission = rememberStoragePermissionRequest { ok ->
        manageGranted = currentGranted()
        if (ok) {
            showSnack("已获得文件访问权限")
        } else if (managePermission.isAndroid11Plus) {
            showSnack("未授权。请在系统设置的\"所有文件访问\"里开启本应用")
        } else {
            showSnack("未授权。你可以在系统设置中开启后再试")
        }
    }

    // Android 13+ 通知权限请求
    val requestNotificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            showSnack("未授予通知权限，将无法在后台显示进度通知")
        }
    }

    // 系统目录选择器（SAF）挑选自定义输出目录
    val treeLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            storage.persistTreePermission(uri)
            appPrefs.setOutput(uri.toString())
            showSnack("已设置输出目录")
        }
    }

    // 底部弹层 / 内置浏览器 / 对话框的显隐
    var showOutputSheet by remember { mutableStateOf(false) }
    var showBrowser by remember { mutableStateOf(false) }
    var showLicenseDialog by remember { mutableStateOf(false) }
    var showClearWorkspaceDialog by remember { mutableStateOf(false) }

    // 内部工作区当前占用（null = 尚未统计完）；在 IO 线程统计
    var workspaceBytes by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(Unit) {
        workspaceBytes = withContext(Dispatchers.IO) {
            dirBytes(fileStore.workspaceRoot())
        }
    }

    /**
     * 按“自定义目录的选择方式”打开系统 SAF 选择器或内置文件浏览器。
     * （对应 Dart `_pickCustomDir`）
     */
    fun pickCustomDir() {
        if (settings.dirPickerMode == "manage") {
            if (!managePermission.isGranted()) {
                showSnack(
                    "需要\"所有文件访问\"权限才能浏览整台设备；" +
                        "也可以把选择方式改成\"系统目录选择器\""
                )
                return
            }
            showBrowser = true
        } else {
            // 用户取消时回调 uri 为 null，无需处理
            treeLauncher.launch(null)
        }
    }

    /** 确认后清理工作区，并用 SnackBar 反馈释放的空间（对应 Dart `_confirmClearWorkspace`）。 */
    fun clearWorkspace() {
        scope.launch {
            val r = withContext(Dispatchers.IO) { fileStore.clearWorkspace() }
            // formatBytes 接收 Int；释放字节数做上限保护
            val freed = formatBytes(r.released.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            val msg = when {
                r.failed.isNotEmpty() -> {
                    "已清理部分工作区${if (r.released > 0) "，释放 $freed" else ""}；" +
                        "${r.failed.size} 项残留未能删除"
                }

                r.released > 0 -> "已清理工作区，释放 $freed"
                else -> "工作区已经是空的"
            }
            // 清理后重新统计占用（clearWorkspace 已重建空目录）
            workspaceBytes = withContext(Dispatchers.IO) { dirBytes(fileStore.workspaceRoot()) }
            showSnack(msg)
        }
    }

    /** 收集权限诊断链路并复制到剪贴板（对应 Dart `_copyDiagnosis`）。 */
    fun copyDiagnosis() {
        val statusText = when (manageGranted) {
            true -> "granted"
            false -> "denied"
            null -> "null"
        }
        val lines = buildList {
            add("manageStatus=$statusText")
            add("实测可读=${managePermission.canReadSharedStorage()}")
            addAll(storage.diagnose())
        }
        try {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("权限诊断", lines.joinToString("\n")))
            showSnack("诊断信息已复制，请粘贴发送给开发者")
        } catch (_: Exception) {
            showSnack("复制诊断信息失败")
        }
    }

    /** 通知开关：Android 13+ 首次开启时申请通知权限（对应 Dart 的 onChanged 逻辑）。 */
    @android.annotation.SuppressLint("InlinedApi")
    fun toggleNotifications(on: Boolean) {
        if (on && storage.sdkInt >= 33) {
            requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        appPrefs.setNotificationsEnabled(on)
    }

    // 版本号（原 Dart 用 package_info_plus，这里读原生包信息）
    val versionText = remember {
        try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                val legacyCode = info.versionCode.toLong()
                legacyCode
            }
            "FormatFactory v${info.versionName}+$code"
        } catch (_: Exception) {
            "FormatFactory"
        }
    }

    val publicDirText = remember { fileStore.publicDirText(MediaKind.VIDEO) }
    val appOutputDirText = remember { fileStore.appOutputDirText() }

    // 内置文件浏览器：整屏切换（对应 Dart 的 Navigator.push(FileBrowserPage)）
    if (showBrowser) {
        FileBrowserPage(
            extensions = emptyList(),
            pickDirectory = true,
            initialPath = "/storage/emulated/0",
            title = "选择输出目录",
            onDone = { picked ->
                showBrowser = false
                val root = picked.firstOrNull()
                if (!root.isNullOrEmpty()) {
                    appPrefs.setOutput(root)
                    showSnack("已设置输出目录：$root")
                }
            },
            onBack = { showBrowser = false },
        )
        return
    }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        // 外壳 Scaffold 已处理系统栏缩进，这里不再重复加
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            // ---------- 输出位置 ----------
            SectionTitle("输出位置")
            OutputCard(
                target = settings.outputTarget,
                publicDirText = publicDirText,
                appDirText = appOutputDirText,
                onChange = { showOutputSheet = true },
            )
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    "默认保存在手机\"下载\"目录的 FormatExport 下：文件管理器里直接可见、" +
                        "卸载应用也不会丢。也可以改成\"应用专属目录\"（无需权限、卸载即删）" +
                        "或你自选的目录；自选目录不可写时会自动退回应用专属目录并在转换时提示。",
                    style = typography.bodySmall.copy(color = scheme.outline),
                    modifier = Modifier.padding(12.dp),
                )
            }
            Spacer(Modifier.height(12.dp))

            // ---------- 自定义目录的选择方式 ----------
            SectionTitle("自定义目录的选择方式")
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    SimpleRow(
                        leading = Icons.Default.Search,
                        title = "系统目录选择器",
                        subtitle = "用系统界面挑选目录，无需任何权限（推荐）",
                        trailing = if (settings.dirPickerMode == "saf") {
                            {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "已选择",
                                    tint = scheme.primary,
                                )
                            }
                        } else {
                            null
                        },
                        onClick = { appPrefs.setDirPickerMode("saf") },
                    )
                    HorizontalDivider()
                    SimpleRow(
                        leading = Icons.AutoMirrored.Filled.List,
                        title = "内置文件浏览器",
                        subtitle = "可进入 Android/data 等系统选择器打不开的目录（需\"文件管理权限\"）",
                        trailing = if (settings.dirPickerMode == "manage") {
                            {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "已选择",
                                    tint = scheme.primary,
                                )
                            }
                        } else {
                            null
                        },
                        onClick = { appPrefs.setDirPickerMode("manage") },
                    )
                }
            }
            Spacer(Modifier.height(12.dp))

            // ---------- 缓存与工作区 ----------
            SectionTitle("缓存与工作区")
            Card(modifier = Modifier.fillMaxWidth()) {
                SimpleRow(
                    leading = Icons.Default.Delete,
                    title = "清理工作区",
                    subtitle = if (busy) {
                        "有任务正在排队或执行，结束后才能清理"
                    } else {
                        "删除脱壳 / 转码 / B站导入留下的工作副本（不影响已导出的成品）" +
                            (workspaceBytes?.let { "\n当前占用：${bytesLabel(it)}" } ?: "")
                    },
                    enabled = !busy,
                    onClick = if (busy) null else ({ showClearWorkspaceDialog = true }),
                )
            }
            Spacer(Modifier.height(12.dp))

            // ---------- 通知 ----------
            SectionTitle("通知")
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = scheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("转码通知", style = typography.bodyLarge)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "开启后：转码时在通知栏实时显示进度，" +
                                "并且切到后台 / 锁屏也不会中断。",
                            style = typography.bodySmall.copy(color = scheme.onSurfaceVariant),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = settings.notificationsEnabled,
                        onCheckedChange = { on -> toggleNotifications(on) },
                    )
                }
            }
            Spacer(Modifier.height(12.dp))

            // ---------- 性能 ----------
            SectionTitle("性能")
            PerformanceCard(
                concurrentTasks = settings.concurrentTasks,
                onChange = { n -> appPrefs.setConcurrentTasks(n) },
            )
            Spacer(Modifier.height(12.dp))

            // ---------- 读取文件方式 ----------
            SectionTitle("读取文件方式")
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    SimpleRow(
                        leading = Icons.Default.Search,
                        title = "系统文件选择器",
                        subtitle = "用系统界面选择文件，无需任何权限，隐私最好",
                        trailing = if (settings.pickerMode == "saf") {
                            {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "已选择",
                                    tint = scheme.primary,
                                )
                            }
                        } else {
                            null
                        },
                        onClick = {
                            appPrefs.setPickerMode("saf")
                            manageGranted = currentGranted()
                        },
                    )
                    HorizontalDivider()
                    SimpleRow(
                        leading = Icons.Default.Lock,
                        title = "文件管理权限",
                        subtitle = "Android 11+ 需开启\"所有文件访问\"，可浏览整台设备",
                        trailing = if (settings.pickerMode == "manage") {
                            {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "已选择",
                                    tint = scheme.primary,
                                )
                            }
                        } else {
                            null
                        },
                        onClick = {
                            appPrefs.setPickerMode("manage")
                            manageGranted = currentGranted()
                        },
                    )
                }
            }
            if (settings.pickerMode == "manage") {
                Spacer(Modifier.height(8.dp))
                PermissionCard(
                    granted = manageGranted == true,
                    isAndroid11Plus = managePermission.isAndroid11Plus,
                    onGrant = { requestStoragePermission() },
                    onCopyDiagnosis = { copyDiagnosis() },
                )
            }
            Spacer(Modifier.height(16.dp))

            // ---------- 关于 ----------
            SectionTitle("关于")
            Card(modifier = Modifier.fillMaxWidth()) {
                SimpleRow(
                    leading = Icons.Default.Info,
                    title = "版本",
                    subtitle = versionText,
                )
            }
            Spacer(Modifier.height(8.dp))
            Card(modifier = Modifier.fillMaxWidth()) {
                SimpleRow(
                    leading = Icons.Default.Star,
                    title = "开源许可与致谢",
                    subtitle = "本项目使用到的开源库与算法参考",
                    trailing = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = scheme.onSurfaceVariant,
                        )
                    },
                    onClick = { showLicenseDialog = true },
                )
            }
        }
    }

    // ---------- 输出位置底部弹层（对应 Dart `_chooseOutput`） ----------
    if (showOutputSheet) {
        ModalBottomSheet(onDismissRequest = { showOutputSheet = false }) {
            Column(modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 12.dp),
                ) {
                    Text("输出位置", style = typography.titleMedium)
                    Text(
                        "选择转换完成的文件保存到哪里",
                        style = typography.bodyMedium.copy(color = scheme.onSurfaceVariant),
                    )
                }
                SheetOption(
                    title = "默认目录（推荐）",
                    subtitle = "手机\"下载\"目录的 FormatExport 下，文件管理器可见",
                    selected = settings.outputTarget == AppSettings.TARGET_DEFAULT,
                    onClick = {
                        showOutputSheet = false
                        appPrefs.setOutput(AppSettings.TARGET_DEFAULT)
                    },
                )
                SheetOption(
                    title = "应用专属目录",
                    subtitle = "无需权限，卸载应用时会被删除",
                    selected = settings.outputTarget == AppSettings.TARGET_APP,
                    onClick = {
                        showOutputSheet = false
                        appPrefs.setOutput(AppSettings.TARGET_APP)
                    },
                )
                SheetOption(
                    title = "选择自定义目录…",
                    subtitle = if (settings.dirPickerMode == "manage") {
                        "用内置文件浏览器挑选（需\"文件管理权限\"）"
                    } else {
                        "用系统目录选择器挑选保存位置"
                    },
                    onClick = {
                        showOutputSheet = false
                        pickCustomDir()
                    },
                )
            }
        }
    }

    // ---------- 清理工作区确认对话框 ----------
    if (showClearWorkspaceDialog) {
        AlertDialog(
            onDismissRequest = { showClearWorkspaceDialog = false },
            title = { Text("清理工作区") },
            text = {
                Text(
                    "将删除应用内部工作区的全部副本：脱壳重复产物、" +
                        "转码中间文件、B站缓存导入镜像等。\n\n" +
                        "已导出到\"下载/FormatExport\"或你自选目录的成品不受影响。"
                )
            },
            dismissButton = {
                TextButton(onClick = { showClearWorkspaceDialog = false }) { Text("取消") }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearWorkspaceDialog = false
                        clearWorkspace()
                    }
                ) { Text("清理") }
            },
        )
    }

    // ---------- 开源许可与致谢对话框 ----------
    if (showLicenseDialog) {
        AlertDialog(
            onDismissRequest = { showLicenseDialog = false },
            title = { Text("开源许可与致谢") },
            text = {
                Text(
                    LICENSE_TEXT,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(onClick = { showLicenseDialog = false }) { Text("知道了") }
            },
        )
    }
}

/// 递归统计目录内所有文件字节数（失败项按 0 计；仅用于展示工作区占用）。
private fun dirBytes(root: java.io.File): Long {
    return try {
        var total = 0L
        root.walkTopDown().forEach { e ->
            if (e.isFile) {
                try {
                    total += e.length()
                } catch (_: Exception) {
                }
            }
        }
        total
    } catch (_: Exception) {
        0L
    }
}

/// 字节数 -> 可读文本；0 显示 "0 B"（formatBytes(0) 返回空串）。
private fun bytesLabel(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    return formatBytes(bytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
}

/// 小节标题（14sp 半粗，对应 Dart `_sectionTitle`）。
@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

/// 通用设置行：图标 + 标题 + 副标题 + 可选尾部件，支持点击与禁用态。
@Composable
private fun SimpleRow(
    leading: ImageVector,
    title: String,
    subtitle: String,
    trailing: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val clickModifier = if (onClick != null) {
        Modifier.clickable(enabled = enabled, onClick = onClick)
    } else {
        Modifier
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(clickModifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = leading,
            contentDescription = null,
            tint = if (enabled) scheme.onSurfaceVariant else scheme.outline,
        )
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = typography.bodyLarge,
                color = if (enabled) scheme.onSurface else scheme.outline,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = typography.bodySmall,
                color = if (enabled) scheme.onSurfaceVariant else scheme.outline,
            )
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
    }
}

/// 输出位置卡片：当前目标文案 + 实际路径 + “更改”按钮（对应 Dart `_outputTile`）。
@Composable
private fun OutputCard(
    target: String,
    publicDirText: String,
    appDirText: String,
    onChange: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val isDefault = target == AppSettings.TARGET_DEFAULT
    val isApp = target == AppSettings.TARGET_APP
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(scheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.List,
                    contentDescription = null,
                    tint = scheme.onSecondaryContainer,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "输出位置",
                    style = typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = when {
                        isDefault -> "默认目录（Download/FormatExport）"
                        isApp -> "应用专属目录"
                        else -> "自定义目录"
                    },
                    style = typography.bodyMedium,
                )
                if (isDefault) {
                    Text(
                        text = publicDirText,
                        style = typography.bodySmall.copy(color = scheme.onSurfaceVariant),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else if (isApp) {
                    Text(
                        text = appDirText,
                        style = typography.bodySmall.copy(color = scheme.onSurfaceVariant),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Text(
                        text = target,
                        style = typography.bodySmall.copy(color = scheme.onSurfaceVariant),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            TextButton(onClick = onChange) { Text("更改") }
        }
    }
}

/// 性能卡片：并行任务数（1~8）下拉选择。
@Composable
private fun PerformanceCard(concurrentTasks: Int, onChange: (Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    var expanded by remember { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Default.Refresh,
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("并行任务数", style = typography.bodyLarge)
                Spacer(Modifier.height(2.dp))
                Text(
                    "同时执行任务数；1=串行，数值越高越耗 CPU/内存，视频软编建议 1~2",
                    style = typography.bodySmall.copy(color = scheme.onSurfaceVariant),
                )
            }
            Box {
                TextButton(onClick = { expanded = true }) {
                    Text("$concurrentTasks")
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = "选择并行任务数",
                    )
                }
                DropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false },
                ) {
                    for (n in 1..8) {
                        DropdownMenuItem(
                            text = { Text("$n") },
                            onClick = {
                                expanded = false
                                onChange(n)
                            },
                        )
                    }
                }
            }
        }
    }
}

/// 文件管理权限卡片：状态、说明、去授权按钮、复制诊断信息（对应 Dart `_permissionCard`）。
@Composable
private fun PermissionCard(
    granted: Boolean,
    isAndroid11Plus: Boolean,
    onGrant: () -> Unit,
    onCopyDiagnosis: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (granted) Icons.Default.Check else Icons.Default.Lock,
                    contentDescription = null,
                    tint = if (granted) SuccessColor else scheme.error,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = if (granted) "文件管理权限已开启" else "文件管理权限未开启",
                    style = typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = when {
                    granted -> "已开启：可以浏览整台设备的文件。"
                    isAndroid11Plus -> "Android 11+：需要到系统设置里开启\"所有文件访问\"，" +
                        "才能用文件管理权限读取文件。"
                    else -> "Android 10 及以下：需要授予存储权限后才能浏览文件。"
                },
                style = typography.bodySmall,
            )
            Spacer(Modifier.height(12.dp))
            if (!granted) {
                FilledTonalButton(
                    onClick = onGrant,
                    modifier = Modifier.align(Alignment.Start),
                ) { Text("去授权") }
                Spacer(Modifier.height(4.dp))
            }
            // 权限链路诊断：一键复制整条判定结果（原生权限 / AppOps / 实测），
            // 供用户回贴定位个别 ROM（如鸿蒙）的假授予问题
            TextButton(
                onClick = onCopyDiagnosis,
                modifier = Modifier.align(Alignment.Start),
            ) { Text("复制权限诊断信息") }
        }
    }
}

/// 底部弹层里的一个选项行。
@Composable
private fun SheetOption(
    title: String,
    subtitle: String,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = typography.bodyLarge)
            Text(
                subtitle,
                style = typography.bodySmall.copy(color = scheme.onSurfaceVariant),
            )
        }
        if (selected) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = "已选择",
                tint = scheme.primary,
            )
        }
    }
}
