@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.starksky16.formatfactory.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.starksky16.formatfactory.data.AppPrefs
import com.starksky16.formatfactory.data.FileStore
import com.starksky16.formatfactory.data.HistoryRepository
import com.starksky16.formatfactory.data.ShareHelper
import com.starksky16.formatfactory.domain.ConvertTask
import com.starksky16.formatfactory.domain.HistoryEntry
import com.starksky16.formatfactory.domain.MediaKind
import com.starksky16.formatfactory.domain.TaskStatus
import com.starksky16.formatfactory.domain.compressEffectText
import com.starksky16.formatfactory.service.TaskQueue
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

/// 压缩任务的 presetId（与 Dart FfmpegEngine.compressPresetId 一致）。
private const val COMPRESS_PRESET_ID = "video_compress"

/// 成功状态绿色（与 Dart 版 const Color(0xFF2E7D32) 一致）。
// SuccessColor 已改为 FormatFactoryTheme.kt 里的 successColor() composable（深色模式用亮绿）。

/// 转码历史页：展示历史记录，支持 再次转换 / 分享 / 删除。
///
/// 原 Dart 的 HistoryPage：外壳（AppBar / 底部导航）由 HomeShell 提供；
/// “清空历史”按钮也在 HomeShell 顶栏，这里不重复。
@Composable
fun HistoryPage(modifier: Modifier = Modifier) {
    val history: HistoryRepository = koinInject()
    val entries by history.entries.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    // 首次进入时从数据库加载（Dart 的 FutureProvider 在首次 watch 时加载）
    LaunchedEffect(Unit) {
        try {
            history.refresh()
        } catch (_: Exception) {
            // 读取失败时保持空列表，避免崩溃
        }
    }

    fun showSnack(text: String) {
        scope.launch { snackbarHostState.showSnackbar(text) }
    }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        // 外壳 Scaffold 已处理系统栏缩进，这里不再重复加
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        if (entries.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                EmptyHistory()
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(bottom = 8.dp),
            ) {
                items(entries, key = { it.taskId }) { entry ->
                    HistoryTile(entry = entry, onSnack = { text -> showSnack(text) })
                }
            }
        }
    }
}

/// 空历史提示。
@Composable
private fun EmptyHistory() {
    val outline = MaterialTheme.colorScheme.outline
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.List,
            contentDescription = null,
            modifier = Modifier.size(72.dp),
            tint = outline,
        )
        Spacer(Modifier.height(16.dp))
        Text("暂无历史记录")
        Spacer(Modifier.height(8.dp))
        Text(
            "转换过的任务会按时间保存在这里，可一键重试",
            textAlign = TextAlign.Center,
            color = outline,
        )
    }
}

/// 单条历史记录卡片。
@Composable
private fun HistoryTile(entry: HistoryEntry, onSnack: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val history: HistoryRepository = koinInject()
    val appPrefs: AppPrefs = koinInject()
    val fileStore: FileStore = koinInject()
    val taskQueue: TaskQueue = koinInject()
    val legacyGate = rememberLegacyStorageGate()

    val scheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val status = entry.status
    val statusColor = when (status) {
        TaskStatus.SUCCEEDED -> successColor()
        TaskStatus.FAILED -> scheme.error
        TaskStatus.CANCELED -> scheme.outline
        TaskStatus.RUNNING, TaskStatus.QUEUED -> scheme.primary
    }

    // 右上角“更多”菜单展开状态
    var menuExpanded by remember { mutableStateOf(false) }

    // 压缩任务且成功时显示体积对比；其余情况为空（不显示）
    val effect = effectLine(entry)

    fun onAction(action: String) {
        when (action) {
            "delete" -> scope.launch {
                try {
                    history.remove(entry.taskId)
                } catch (_: Exception) {
                    onSnack("删除历史失败")
                }
            }

            "share" -> {
                if (!File(entry.outputPath).exists()) {
                    onSnack("输出文件已不存在")
                } else {
                    if (!ShareHelper.shareFile(context, entry.outputPath)) {
                        onSnack("分享失败")
                    }
                }
            }

            "retry" -> {
                if (!File(entry.inputPath).exists()) {
                    onSnack("源文件已不存在，无法重试")
                    return
                }
                legacyGate(appPrefs.settings.value.targetOf(entry.kind)) {
                    scope.launch {
                        try {
                            onSnack(
                                enqueueRetry(
                                    entry = entry,
                                    appPrefs = appPrefs,
                                    fileStore = fileStore,
                                    taskQueue = taskQueue,
                                )
                            )
                        } catch (e: Exception) {
                            onSnack("重试失败：${e.message ?: e}")
                        }
                    }
                }
            }
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(statusColor.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = kindIcon(entry.kind),
                    contentDescription = null,
                    tint = statusColor,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    entry.inputName,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "${entry.presetName} · ${entry.settings.summary}",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (effect.isNotEmpty()) {
                    Text(
                        effect,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = typography.bodySmall.copy(color = scheme.outline),
                    )
                }
                Text(
                    "${status.label} · ${shortTime(entry.finishedAt)}",
                    style = typography.bodySmall.copy(color = scheme.outline),
                )
            }
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = "更多操作")
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text("再次转换") },
                        onClick = {
                            menuExpanded = false
                            onAction("retry")
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("分享输出文件") },
                        onClick = {
                            menuExpanded = false
                            onAction("share")
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("删除这条记录") },
                        onClick = {
                            menuExpanded = false
                            onAction("delete")
                        },
                    )
                }
            }
        }
    }
}

/// 媒体类别图标（Dart 的 videocam/music_note/image 换成核心图标）。
private fun kindIcon(kind: MediaKind) = when (kind) {
    MediaKind.VIDEO -> Icons.Default.PlayArrow
    MediaKind.AUDIO -> Icons.Default.Favorite
    MediaKind.IMAGE -> Icons.Default.Star
}

/// 压缩任务且成功时显示体积对比；其余情况为空（不显示）。
private fun effectLine(entry: HistoryEntry): String {
    if (entry.status != TaskStatus.SUCCEEDED ||
        entry.presetId != COMPRESS_PRESET_ID
    ) {
        return ""
    }
    val inputBytes = entry.inputBytes ?: return ""
    val f = File(entry.outputPath)
    val outBytes = if (f.exists()) f.length().toInt() else 0
    return compressEffectText(inputBytes, outBytes)
}

/// 历史记录时间 -> "M-dd HH:mm"（Dart `_shortTime`：月不补零，日/时/分补零）。
private fun shortTime(epochMillis: Long): String {
    val fmt = SimpleDateFormat("M-dd HH:mm", Locale.US)
    return fmt.format(Date(epochMillis))
}

/// 把一条历史记录重新加入任务队列，返回要提示用户的文案。
///
/// 与 Dart `_onAction('retry')` 一致：
///  - 脱壳任务（presetId 形如 unlock_ncm）：输出目录按“当前设置”重新解析，
///    走 resolve（默认输出走 MediaStore 导入，产物先落内部工作区再搬运）。
///  - 普通任务：按当前输出位置生成新的输出路径（plan），不覆盖已有文件。
private suspend fun enqueueRetry(
    entry: HistoryEntry,
    appPrefs: AppPrefs,
    fileStore: FileStore,
    taskQueue: TaskQueue,
): String {
    val target = appPrefs.settings.value.targetOf(entry.kind)

    if (entry.presetId.startsWith("unlock_")) {
        val out = withContext(Dispatchers.IO) {
            fileStore.resolve(entry.kind, target)
        }
        val task = ConvertTask(
            id = TaskQueue.newId(),
            kind = entry.kind,
            inputPath = entry.inputPath,
            inputName = entry.inputName,
            presetId = entry.presetId,
            presetName = entry.presetName,
            settings = entry.settings,
            outputPath = out.dir.path,
            createdAt = System.currentTimeMillis(),
            unlockFormat = entry.presetId.substring("unlock_".length),
            unlockDestDir = out.dir.path,
            safTreeUri = out.safTreeUri,
            mediaStoreDir = out.mediaStoreDir,
        )
        taskQueue.enqueue(listOf(task))
        return out.warning?.let { "$it；已加入任务队列" } ?: "已加入任务队列"
    }

    val dot = entry.outputPath.lastIndexOf('.')
    val ext = if (dot >= 0) entry.outputPath.substring(dot + 1) else "mp4"
    val plan = withContext(Dispatchers.IO) {
        fileStore.plan(entry.kind, entry.inputName, ext, target)
    }
    val task = ConvertTask(
        id = TaskQueue.newId(),
        kind = entry.kind,
        inputPath = entry.inputPath,
        inputName = entry.inputName,
        presetId = entry.presetId,
        presetName = entry.presetName,
        settings = entry.settings,
        outputPath = plan.path,
        createdAt = System.currentTimeMillis(),
        safTreeUri = plan.safTreeUri,
        mediaStoreDir = plan.mediaStoreDir,
    )
    taskQueue.enqueue(listOf(task))
    return plan.warning?.let { "$it；已加入任务队列" } ?: "已加入任务队列"
}
