@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.starksky16.formatfactory.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.starksky16.formatfactory.data.AppPrefs
import com.starksky16.formatfactory.data.FileStore
import com.starksky16.formatfactory.data.ManagePermission
import com.starksky16.formatfactory.data.StorageRepository
import com.starksky16.formatfactory.domain.BiliCache
import com.starksky16.formatfactory.domain.BiliCacheItem
import com.starksky16.formatfactory.domain.ConvertSettings
import com.starksky16.formatfactory.domain.ConvertTask
import com.starksky16.formatfactory.domain.MediaKind
import com.starksky16.formatfactory.domain.formatBytes
import com.starksky16.formatfactory.domain.formatClock
import com.starksky16.formatfactory.domain.presetById
import com.starksky16.formatfactory.domain.presetsFor
import com.starksky16.formatfactory.service.TaskQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.io.File

/// B站缓存转视频：选缓存目录 → 解析出「视频流 + 音频流」→ 合并成普通 MP4 入队。
///
/// B站客户端把一集视频拆成 video.m4s（画面）与 audio.m4s（声音）两个文件，
/// 普通播放器打不开；本页把它们无损合并成一个 MP4（不重新编码，几秒完成）。
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BiliPage(onDone: (Int) -> Unit, onBack: () -> Unit) {
    val appPrefs: AppPrefs = koinInject()
    val fileStore: FileStore = koinInject()
    val taskQueue: TaskQueue = koinInject()
    val storage: StorageRepository = koinInject()
    val managePermission: ManagePermission = koinInject()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var rootPath by remember { mutableStateOf<String?>(null) }
    var items by remember { mutableStateOf<List<BiliCacheItem>>(emptyList()) }
    /// 已勾选的条目（key = 条目目录，保证唯一）。
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var scanning by remember { mutableStateOf(false) }
    /// SAF 副本镜像进行中（Android 13+ fallback，整树拷贝耗时不定）。
    var importing by remember { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    var reencode by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    /// 手机上探测到的默认缓存目录（用于“直接读取”快捷按钮）。
    var defaultRoot by remember { mutableStateOf<String?>(null) }
    var showBrowser by remember { mutableStateOf(false) }
    var pendingAfterGrant by remember { mutableStateOf<(() -> Unit)?>(null) }

    // 探测 B站默认缓存目录是否存在（不存在就只提供手动选择）。
    LaunchedEffect(Unit) {
        defaultRoot = withContext(Dispatchers.IO) {
            BiliCache.COMMON_ROOTS.firstOrNull { path ->
                try {
                    File(path).exists()
                } catch (_: Exception) {
                    false
                }
            }
        }
    }

    fun showSnack(text: String) {
        scope.launch { snackbarHostState.showSnackbar(text) }
    }

    /// 扫描指定目录；解析失败给出提示而不是崩溃。
    fun scan(path: String) {
        scope.launch {
            scanning = true
            error = null
            items = emptyList()
            selected = emptySet()
            rootPath = path
            try {
                val found = withContext(Dispatchers.IO) { BiliCache.scan(path) }
                items = found
                selected = found.map { it.sourceDir }.toSet()
                scanning = false
                if (found.isEmpty()) {
                    snackbarHostState.showSnackbar(
                        "这个目录里没有找到 B站缓存（需要包含 entry.json 与 " +
                            "video.m4s / audio.m4s）。可以选上一级目录再试。",
                    )
                }
            } catch (e: Exception) {
                scanning = false
                val detail = (e.message ?: e.toString()).removePrefix("Exception: ")
                error = "读取失败：$detail\n" +
                    "请确认已开启\"所有文件访问\"权限，且该目录确实是 B站缓存目录。"
            }
        }
    }

    // 授权结果回来：已授权就执行挂起动作，否则提示去设置页开启。
    val requestPermission = rememberStoragePermissionRequest { granted ->
        val action = pendingAfterGrant
        pendingAfterGrant = null
        if (granted) {
            action?.invoke()
        } else {
            showSnack(
                "需要\"文件管理权限（所有文件访问）\"才能读取 Android/data 下的缓存" +
                    "。请在系统弹窗或设置页中开启后重试。",
            )
        }
    }

    /// B站缓存位于 Android/data 下，系统文件选择器（SAF）看不到 →
    /// 必须用“文件管理权限” + 内置文件浏览器来选目录。
    fun pickDirectory() {
        if (managePermission.isGranted()) {
            showBrowser = true
        } else {
            pendingAfterGrant = { showBrowser = true }
            requestPermission()
        }
    }

    /// Android 13+ 的系统限制：其他应用的 Android/data 直读被彻底封死
    ///（“所有文件访问”也读不了，SAF 也进不去那个目录）。
    /// fallback：用户用系统文件管理器把缓存目录复制到普通位置（如“下载”），
    /// 这里选副本目录 → 原生整树镜像进工作区 → 用现有扫描逻辑跑镜像。
    val openTree = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        storage.persistTreePermission(uri)
        scope.launch {
            importing = true
            error = null
            try {
                val work = withContext(Dispatchers.IO) { fileStore.workDir(MediaKind.VIDEO) }
                val destDir = File(work, "BiliImport").absolutePath
                val r = withContext(Dispatchers.IO) {
                    storage.importTree(uri.toString(), destDir)
                }
                if (r == null) {
                    importing = false
                    snackbarHostState.showSnackbar(
                        "导入失败：无法读取所选目录，请确认选的是复制出来的缓存副本目录",
                    )
                    return@launch
                }
                if (r.files == 0) {
                    importing = false
                    snackbarHostState.showSnackbar(
                        "所选目录是空的。请确认选的是复制出来的 download 目录" +
                            "（里面应有以数字命名的子文件夹和 entry.json）",
                    )
                    return@launch
                }
                importing = false
                scan(r.mirrorDir)
            } catch (e: Exception) {
                importing = false
                snackbarHostState.showSnackbar(
                    "导入失败：无法读取所选目录，请确认选的是复制出来的缓存副本目录",
                )
            }
        }
    }

    fun toggleSelected(sourceDir: String, checked: Boolean) {
        selected = if (checked) selected + sourceDir else selected - sourceDir
    }

    val legacyGate = rememberLegacyStorageGate()

    fun doEnqueue(picked: List<BiliCacheItem>, target: String) {
        submitting = true
        scope.launch {
            val now = System.currentTimeMillis()
            val reencodeNow = reencode
            val preset =
                presetById(MediaKind.VIDEO, "mp4_h264") ?: presetsFor(MediaKind.VIDEO).first()
            val settings = ConvertSettings(
                preset.fields.associate { it.key to it.initialValue },
            )

            val tasks = mutableListOf<ConvertTask>()
            var warning: String? = null
            // 同批任务的批内去重：番剧多集同名时路径一次性生成，防止撞车
            val claimed = mutableSetOf<String>()
            for (item in picked) {
                // 纯音频缓存输出 m4a；重新编码只对“有画面”的条目有意义
                val doEncode = reencodeNow && item.hasVideo
                val ext = if (item.hasVideo) "mp4" else "m4a"
                val name = BiliCache.safeFileName(item.title)
                val plan = withContext(Dispatchers.IO) {
                    fileStore.plan(MediaKind.VIDEO, "$name.$ext", ext, target, claimed)
                }
                if (warning == null) warning = plan.warning
                tasks.add(
                    ConvertTask(
                        id = TaskQueue.newId(),
                        kind = MediaKind.VIDEO,
                        inputPath = item.videoPath,
                        inputName = "$name.$ext",
                        presetId = if (doEncode) preset.id else BiliCache.COPY_PRESET_ID,
                        presetName = if (doEncode) "MP4（重新编码）" else "MP4（缓存合并）",
                        settings = if (doEncode) settings else ConvertSettings.empty,
                        outputPath = plan.path,
                        createdAt = now,
                        mergeAudioPath = item.audioPath,
                        safTreeUri = plan.safTreeUri,
                        mediaStoreDir = plan.mediaStoreDir,
                        inputDurationSeconds = item.durationSeconds,
                    ),
                )
            }
            taskQueue.enqueue(tasks)
            submitting = false
            warning?.let { msg ->
                // 页面的 SnackbarHost 会随入队成功被卸载，用 Toast 保证降级提示能看见；
                // 成功数量由首页入队回调里的 Snackbar 统一提示。
                Toast.makeText(
                    context,
                    "$msg；已把 ${tasks.size} 个缓存视频加入队列",
                    Toast.LENGTH_LONG,
                ).show()
            }
            onDone(tasks.size)
        }
    }

    /// 把勾选的缓存视频加入统一任务队列（走和普通转换一样的后台队列）。
    fun enqueue() {
        val picked = items.filter { selected.contains(it.sourceDir) }
        if (picked.isEmpty() || submitting) return
        val target = appPrefs.settings.value.outputTarget
        legacyGate(target) { doEnqueue(picked, target) }
    }

    // 内建文件浏览器选目录（需要“所有文件访问”权限）
    if (showBrowser) {
        FileBrowserPage(
            extensions = emptyList(),
            pickDirectory = true,
            initialPath = rootPath ?: defaultRoot,
            title = "选择 B站缓存目录",
            onDone = { paths ->
                showBrowser = false
                if (paths.isNotEmpty()) scan(paths.first())
            },
            onBack = { showBrowser = false },
        )
        return
    }

    BackHandler(onBack = onBack)

    val totalBytes = items.filter { selected.contains(it.sourceDir) }.sumOf { it.sizeBytes }
    val allSelected = items.isNotEmpty() && selected.size == items.size

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("B站缓存转视频") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (rootPath != null) {
                        IconButton(
                            onClick = { rootPath?.let { if (!scanning) scan(it) } },
                            enabled = !scanning,
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "重新扫描")
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (items.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(start = 12.dp, top = 4.dp, end = 12.dp, bottom = 10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("重新编码为 H.264（兼容性最好）")
                            Text(
                                "关闭：只做封装合并，几秒完成、画质无损（画面可能是 H.265，" +
                                    "个别老设备播不了）；打开：重新编码，慢但到处都能播",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = reencode,
                            onCheckedChange = { if (!submitting) reencode = it },
                            enabled = !submitting,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = {
                                selected = if (allSelected) {
                                    emptySet()
                                } else {
                                    items.map { it.sourceDir }.toSet()
                                }
                            },
                            enabled = !submitting,
                        ) {
                            Icon(
                                if (allSelected) Icons.Default.Clear else Icons.Default.Check,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(if (allSelected) "全不选" else "全选")
                        }
                        Spacer(Modifier.weight(1f))
                        Text(
                            "已选 ${selected.size} 项 · ${formatBytes(totalBytes.toInt())}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Button(
                        onClick = { enqueue() },
                        enabled = selected.isNotEmpty() && !submitting,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (submitting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = LocalContentColor.current,
                            )
                        } else {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (submitting) {
                                "正在加入队列…"
                            } else {
                                "合并并加入队列 (${selected.size})"
                            },
                        )
                    }
                }
            }
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when {
                importing -> BiliCentered {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "正在复制缓存副本到工作区…\n取决于缓存大小，可能需要一会儿",
                        textAlign = TextAlign.Center,
                    )
                }
                scanning -> BiliCentered {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(12.dp))
                    Text("正在扫描缓存目录…")
                }
                error != null -> BiliCentered {
                    Icon(
                        Icons.Default.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(40.dp),
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(error.orEmpty(), textAlign = TextAlign.Center)
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = { pickDirectory() }) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("重新选择目录")
                    }
                }
                items.isEmpty() -> BiliEmptyView(
                    defaultRoot = defaultRoot,
                    onScanDefault = { path -> scan(path) },
                    onPickDirectory = { pickDirectory() },
                    onImportViaSaf = { openTree.launch(null) },
                )
                else -> BiliListView(
                    cacheItems = items,
                    rootPath = rootPath,
                    selected = selected,
                    onToggle = { sourceDir, checked -> toggleSelected(sourceDir, checked) },
                )
            }
        }
    }
}

@Composable
private fun BiliCentered(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
        content = content,
    )
}

/// 还没选目录 / 目录里没有缓存时的说明页。
@Composable
private fun BiliEmptyView(
    defaultRoot: String?,
    onScanDefault: (String) -> Unit,
    onPickDirectory: () -> Unit,
    onImportViaSaf: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            Icons.AutoMirrored.Filled.List,
            contentDescription = null,
            modifier = Modifier.size(56.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            "把 B站缓存的视频合并成普通 MP4",
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "B站客户端把一集视频拆成 video.m4s（画面）和 audio.m4s（声音）两个文件，" +
                "普通播放器打不开。这里把它们无损合并成一个 MP4 —— 不重新编码，画质不变，" +
                "几秒钟就能完成。",
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(16.dp))
        if (defaultRoot != null) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onScanDefault(defaultRoot) }
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.AutoMirrored.Filled.List, contentDescription = null)
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text("读取默认缓存目录")
                        Text(
                            defaultRoot,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        Button(
            onClick = onPickDirectory,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                Icons.Default.Add,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text("选择缓存目录")
        }
        Spacer(Modifier.height(16.dp))
        // Android 13+ 系统封死其他应用 Android/data 的直读与 SAF 访问，
        // 内置浏览器这条路在那之后系统上走不通 → 提供“副本导入”
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    "系统限制时的替代导入（Android 13+）",
                    style = MaterialTheme.typography.titleSmall,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "如果你的系统不允许应用读取 B站缓存目录（选目录后报读取失败" +
                        "就是这种情况）：\n" +
                        "1. 用系统自带\"文件管理\"找到并进入 " +
                        "Android/data/tv.danmaku.bili/download\n" +
                        "2. 把整个 download 文件夹复制到普通位置（如\"下载\"）\n" +
                        "3. 点下面按钮，选中复制出来的那个目录",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedButton(onClick = onImportViaSaf) {
                    Icon(
                        Icons.Default.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("从缓存副本目录导入")
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            "缓存目录一般是：\n" +
                "/storage/emulated/0/Android/data/tv.danmaku.bili/download\n" +
                "（选 download 目录或它的上级都行；需要\"所有文件访问\"权限，" +
                "下面会用应用内文件浏览器让你挑目录）",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.outline,
        )
    }
}

/// 找到的缓存视频列表（默认全选，用户可取消）。
@Composable
private fun BiliListView(
    cacheItems: List<BiliCacheItem>,
    rootPath: String?,
    selected: Set<String>,
    onToggle: (String, Boolean) -> Unit,
) {
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        item {
            Text(
                "共 ${cacheItems.size} 个缓存视频，默认全部勾选\n${rootPath ?: ""}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 4.dp),
            )
        }
        item { HorizontalDivider() }
        items(cacheItems, key = { it.sourceDir }) { item ->
            val isSelected = selected.contains(item.sourceDir)
            val parts = buildList {
                add(item.qualityTag)
                if (item.sizeBytes > 0) add(formatBytes(item.sizeBytes.toInt()))
                item.durationSeconds?.let { add(formatClock(it)) }
                if (!item.hasVideo) add("仅音频")
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggle(item.sourceDir, !isSelected) }
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = { onToggle(item.sourceDir, it) },
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 8.dp),
                ) {
                    Text(
                        item.title,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        parts.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!item.complete) {
                        Text(
                            "⚠ 这集在客户端里可能还没下载完整",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}
