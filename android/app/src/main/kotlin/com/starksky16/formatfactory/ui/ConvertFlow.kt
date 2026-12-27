@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.starksky16.formatfactory.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.sp
import com.starksky16.formatfactory.data.AppPrefs
import com.starksky16.formatfactory.data.ManagePermission
import com.starksky16.formatfactory.data.MediaProbe
import com.starksky16.formatfactory.data.UriFileHelper
import com.starksky16.formatfactory.domain.MediaKind
import com.starksky16.formatfactory.domain.formatBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.io.File

/// 各类别允许选择的扩展名（系统文件选择器 / 内建浏览器用来过滤）。
val kVideoExtensions: List<String> = listOf(
    "mp4", "mkv", "mov", "avi", "wmv", "flv", "webm", "m4v", "3gp",
    "mpg", "mpeg", "mts", "m2ts", "ts", "rm", "rmvb", "f4v", "asf", "vob",
)
val kAudioExtensions: List<String> = listOf(
    "mp3", "wav", "flac", "aac", "m4a", "ogg", "opus", "wma", "amr",
    "ac3", "ape", "aiff", "mka",
)

/// 音频转换允许的输入 = 音频本身 + 视频。
/// 选到视频时由 FFmpeg 只提取里面的音轨（音频预设统一带 `-vn`），
/// 因此“视频转 MP3”这类需求不需要另建入口。
val kAudioInputExtensions: List<String> = kAudioExtensions + kVideoExtensions

val kImageExtensions: List<String> = listOf(
    "jpg", "jpeg", "png", "bmp", "webp", "gif", "tif", "tiff", "ico",
    "heic", "heif", "jfif",
)

/// 按类别取允许选择的扩展名列表。
private fun extensionsOf(kind: MediaKind): List<String> = when (kind) {
    MediaKind.VIDEO -> kVideoExtensions
    MediaKind.AUDIO -> kAudioInputExtensions
    MediaKind.IMAGE -> kImageExtensions
}

/// 转换流程第一步：选择并预览待转换文件。
/// 用户点“选择格式并转换”后在同一页面内切到 ConvertSettingsPage；
/// 那边入队成功会把本次添加的任务数量回调回来，本页再交给首页。
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConvertFlowPage(kind: MediaKind, onDone: (Int) -> Unit, onBack: () -> Unit) {
    val appPrefs: AppPrefs = koinInject()
    val managePermission: ManagePermission = koinInject()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val exts = remember(kind) { extensionsOf(kind) }
    val extsHint = remember(kind) {
        when (kind) {
            MediaKind.AUDIO -> "支持音频（${kAudioExtensions.joinToString(" / ")}），" +
                "也支持视频（${kVideoExtensions.joinToString(" / ")}）——" +
                "选视频时只提取其中的音轨；可一次多选"
            else -> "支持 ${exts.joinToString(" / ")} 等格式，可一次多选"
        }
    }

    var files by remember { mutableStateOf<List<PickedMedia>>(emptyList()) }
    var picking by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showBrowser by remember { mutableStateOf(false) }
    // 等待“所有文件访问”授权返回后要执行的动作
    var pendingAfterGrant by remember { mutableStateOf<(() -> Unit)?>(null) }

    fun showSnack(text: String, long: Boolean = false) {
        scope.launch {
            snackbarHostState.showSnackbar(
                message = text,
                duration = if (long) SnackbarDuration.Long else SnackbarDuration.Short,
            )
        }
    }

    /// 大文件提示：系统选择器（SAF）会先把文件复制进应用缓存再给路径，
    /// 4GB 级视频要等数秒到数十秒；设备浏览模式直接读原路径，零复制。
    fun hintBigFiles(fresh: List<PickedMedia>) {
        val bigThreshold = 1024 * 1024 * 1024
        if (fresh.none { it.sizeBytes > bigThreshold }) return
        showSnack(
            "检测到大文件：系统文件选择器会先把文件复制到应用缓存，" +
                "首次选取可能较慢。建议到「设置 → 文件选择方式」切换为设备浏览，" +
                "直接读取原文件，无需复制。",
            long = true,
        )
    }

    /// 逐个用 FFprobe 读信息（用于显示与算进度）。
    suspend fun probeAll(list: List<PickedMedia>) {
        for (m in list) {
            val info = withContext(Dispatchers.IO) { MediaProbe.probe(m.path) }
            files = files.map {
                if (it.path == m.path) it.copy(info = info, probing = false) else it
            }
        }
    }

    /// 内建文件浏览器选中的路径 → 加入列表（去重）并开始探测。
    fun addPaths(paths: List<String>) {
        val fresh = mutableListOf<PickedMedia>()
        for (p in paths) {
            if (files.any { it.path == p }) continue
            val f = File(p)
            val size = try {
                f.length().toInt()
            } catch (_: Exception) {
                0
            }
            fresh.add(PickedMedia(path = p, name = f.name, sizeBytes = size))
        }
        if (fresh.isEmpty()) return
        files = files + fresh
        scope.launch { probeAll(fresh) }
    }

    // 方式一：系统文件选择器（SAF），无需权限。
    // MIME 用 */* 放开，选完再按扩展名过滤（与 Dart 的 allowedExtensions 等价）。
    val openDocuments = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        scope.launch {
            try {
                val fresh = mutableListOf<PickedMedia>()
                for (uri in uris) {
                    val picked = withContext(Dispatchers.IO) {
                        UriFileHelper.copyToCache(context, uri)
                    } ?: continue
                    if (!exts.contains(UriFileHelper.extensionOf(picked.name))) continue
                    if (files.any { it.path == picked.path }) continue
                    fresh.add(PickedMedia(picked.path, picked.name, picked.sizeBytes))
                }
                if (fresh.isEmpty()) return@launch
                files = files + fresh
                hintBigFiles(fresh)
                probeAll(fresh)
            } catch (e: Exception) {
                showSnack("打开文件选择器失败：$e")
            } finally {
                picking = false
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
            picking = false
            showSnack("需要\"所有文件访问\"权限才能浏览整台设备。请到设置页开启该权限后再试。")
        }
    }

    fun pickFiles() {
        if (picking) return
        when (appPrefs.settings.value.pickerMode) {
            "manage" -> {
                if (managePermission.isGranted()) {
                    showBrowser = true
                } else {
                    picking = true
                    pendingAfterGrant = {
                        picking = false
                        showBrowser = true
                    }
                    requestPermission()
                }
            }
            else -> {
                picking = true
                try {
                    openDocuments.launch(arrayOf("*/*"))
                } catch (e: Exception) {
                    picking = false
                    showSnack("打开文件选择器失败：$e")
                }
            }
        }
    }

    // 第二步（选择格式）：同一页面内切换。入队成功（added > 0）就把任务数交回首页。
    if (showSettings) {
        ConvertSettingsPage(
            kind = kind,
            files = files,
            onDone = { added ->
                if (added > 0) onDone(added) else showSettings = false
            },
            onBack = { showSettings = false },
        )
        return
    }

    // 方式二：文件管理权限 + 自建文件浏览器。
    if (showBrowser) {
        FileBrowserPage(
            extensions = exts,
            onDone = { paths ->
                showBrowser = false
                addPaths(paths)
            },
            onBack = { showBrowser = false },
        )
        return
    }

    BackHandler(onBack = onBack)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("${kind.label}转换") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (files.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = { pickFiles() },
                        enabled = !picking,
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("继续添加")
                    }
                    Spacer(Modifier.width(12.dp))
                    Button(
                        onClick = { showSettings = true },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "选择格式并转换 (${files.size})",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (files.isEmpty()) {
                // 空列表页的提示文案（音频类额外说明“选视频只取音轨”）。
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.List,
                        contentDescription = null,
                        modifier = Modifier.size(72.dp),
                        tint = MaterialTheme.colorScheme.outline,
                    )
                    Spacer(Modifier.height(16.dp))
                    Text("还没有选择文件", fontSize = 16.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        extsHint,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.outline,
                    )
                    Spacer(Modifier.height(24.dp))
                    Button(onClick = { pickFiles() }, enabled = !picking) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("选择文件")
                    }
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(files, key = { it.path }) { m ->
                        val subtitle = buildString {
                            append(formatBytes(m.sizeBytes))
                            append(" · ")
                            when {
                                m.probing -> append("读取信息中…")
                                m.info == null -> append("⚠ 无法识别，可能是不支持的格式")
                                else -> append(m.info.line)
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                modifier = Modifier.size(40.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        kind.label.take(1),
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    m.name,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    subtitle,
                                    maxLines = 2,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(
                                onClick = {
                                    files = files.filterNot { it.path == m.path }
                                },
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "移除")
                            }
                        }
                    }
                }
            }
        }
    }
}
