@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.starksky16.formatfactory.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.starksky16.formatfactory.data.ShareHelper
import com.starksky16.formatfactory.domain.ConvertTask
import com.starksky16.formatfactory.domain.TaskStatus
import com.starksky16.formatfactory.domain.compressEffectText
import com.starksky16.formatfactory.service.TaskQueue
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

/// 压缩任务的 presetId（与 Dart FfmpegEngine.compressPresetId 一致）。
private const val COMPRESS_PRESET_ID = "video_compress"

/// 成功状态绿色（与 Dart 版 const Color(0xFF2E7D32) 一致）。
private val SuccessColor = Color(0xFF2E7D32)

/// 任务列表页：显示全部任务、实时进度，支持取消 / 重试 / 分享 / 删除。
///
/// 原 Dart 的 TasksPage：外壳（AppBar / 底部导航）由 HomeShell 提供，这里只画内容。
@Composable
fun TasksPage(modifier: Modifier = Modifier) {
    val taskQueue: TaskQueue = koinInject()
    val tasks by taskQueue.tasks.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    // 失败任务的错误详情（含 FFmpeg 日志末尾），非空时弹窗展示
    var errorDetail by remember { mutableStateOf<String?>(null) }

    fun showSnack(text: String) {
        scope.launch { snackbarHostState.showSnackbar(text) }
    }

    // 排序：未结束的在前，同样状态按创建时间倒序（与 Dart 版一致）
    val sorted = remember(tasks) {
        tasks.sortedWith(
            compareBy<ConvertTask> { it.status.isFinished }
                .thenByDescending { it.createdAt }
        )
    }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        // 外壳 Scaffold 已处理系统栏缩进，这里不再重复加
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        if (sorted.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                EmptyTasks()
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(bottom = 8.dp),
            ) {
                items(sorted, key = { it.id }) { task ->
                    TaskTile(
                        task = task,
                        onCancel = { scope.launch { taskQueue.cancel(task.id) } },
                        onRetry = { taskQueue.retry(task.id) },
                        onRemove = { taskQueue.remove(task.id) },
                        onShare = {
                            // Dart 行为：产物不存在时提示，否则调系统分享
                            if (!File(task.outputPath).exists()) {
                                showSnack("文件不存在，可能已被删除")
                            } else {
                                if (!ShareHelper.shareFile(context, task.outputPath)) {
                                    showSnack("分享失败")
                                }
                            }
                        },
                        onShowError = {
                            // 读日志文件放 IO 线程，避免阻塞主线程
                            scope.launch {
                                errorDetail = withContext(Dispatchers.IO) { buildErrorDetail(task) }
                            }
                        },
                    )
                }
            }
        }
    }

    // 失败原因弹窗：错误信息 + 输出文件旁 .log 的末尾 4000 字符
    errorDetail?.let { detail ->
        AlertDialog(
            onDismissRequest = { errorDetail = null },
            title = { Text("失败原因") },
            text = {
                SelectionContainer {
                    Text(
                        text = detail,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { errorDetail = null }) { Text("知道了") }
            },
        )
    }
}

/// 空列表提示。
@Composable
private fun EmptyTasks() {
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
        Text("暂无任务")
        Spacer(Modifier.height(8.dp))
        Text(
            "到\"转换\"页选择文件并开始转换，任务会显示在这里",
            textAlign = TextAlign.Center,
            color = outline,
        )
    }
}

/// 单个任务卡片：状态图标 / 进度 / 参数摘要 / 输出说明 / 操作按钮。
@Composable
private fun TaskTile(
    task: ConvertTask,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onRemove: () -> Unit,
    onShare: () -> Unit,
    onShowError: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val status = task.status
    val statusColor = when (status) {
        TaskStatus.QUEUED -> scheme.outline
        TaskStatus.RUNNING -> scheme.primary
        TaskStatus.SUCCEEDED -> SuccessColor
        TaskStatus.FAILED -> scheme.error
        TaskStatus.CANCELED -> scheme.outline
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (status == TaskStatus.FAILED && task.error != null) {
                            Modifier.clickable(onClick = onShowError)
                        } else {
                            Modifier
                        }
                    )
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
                        imageVector = statusIcon(status),
                        contentDescription = null,
                        tint = statusColor,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        task.inputName,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "${task.presetName} · ${task.settings.summary}",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (status == TaskStatus.SUCCEEDED) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            effectLine(task),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            style = typography.bodySmall.copy(color = scheme.outline),
                        )
                    }
                }
                if (!status.isFinished) {
                    Text(status.label, color = statusColor)
                }
            }

            // 运行中：进度条 + 百分比（进度未知时显示“准备中…”）
            if (status == TaskStatus.RUNNING) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                    horizontalAlignment = Alignment.End,
                ) {
                    if (task.progress > 0) {
                        LinearProgressIndicator(
                            progress = { task.progress.coerceIn(0.0, 1.0).toFloat() },
                            modifier = Modifier.fillMaxWidth().height(6.dp),
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(6.dp),
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (task.progress > 0) {
                            "${(task.progress * 100).roundToInt()}%"
                        } else {
                            "准备中…"
                        },
                        style = typography.bodySmall,
                    )
                }
            } else if (status == TaskStatus.QUEUED) {
                Text(
                    "等待前面的任务完成…",
                    style = typography.bodySmall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                )
            }

            // 操作按钮：按状态显隐（取消 / 重试 / 分享 / 删除）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 4.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                if (status == TaskStatus.RUNNING || status == TaskStatus.QUEUED) {
                    IconButton(onClick = onCancel) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "取消",
                            tint = scheme.error,
                        )
                    }
                }
                if (status == TaskStatus.FAILED || status == TaskStatus.CANCELED) {
                    IconButton(onClick = onRetry) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "重试",
                        )
                    }
                }
                if (status == TaskStatus.SUCCEEDED) {
                    IconButton(onClick = onShare) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = "分享文件",
                        )
                    }
                }
                if (status.isFinished) {
                    IconButton(onClick = onRemove) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "删除记录",
                        )
                    }
                }
            }
        }
    }
}

/// 状态图标（Dart 的 schedule/autorenew/check_circle/error/cancel 换成等价核心图标）。
private fun statusIcon(status: TaskStatus): ImageVector = when (status) {
    TaskStatus.QUEUED -> Icons.AutoMirrored.Filled.List
    TaskStatus.RUNNING -> Icons.Default.Refresh
    TaskStatus.SUCCEEDED -> Icons.Default.Check
    TaskStatus.FAILED -> Icons.Default.Warning
    TaskStatus.CANCELED -> Icons.Default.Close
}

/// 成功后的一行说明：
///  - 压缩任务：显示“压前 → 压后（−xx%）”体积对比，外加所在位置
///  - 其他任务：显示“文件在哪”
///  - SAF / 系统下载目录：提示已搬运，并说明内部仍留一份可分享的副本
private fun effectLine(task: ConvertTask): String {
    val where = outputLine(task)
    val inputBytes = task.inputBytes
    if (task.presetId == COMPRESS_PRESET_ID && inputBytes != null) {
        val out = File(task.outputPath)
        val outBytes = if (out.exists()) out.length().toInt() else 0
        val effect = compressEffectText(inputBytes, outBytes)
        return if (effect.isEmpty()) where else "$effect · $where"
    }
    return where
}

/// “文件在哪”的一行说明（与 Dart `_outputLine` 文案一致）。
private fun outputLine(task: ConvertTask): String {
    if (task.safTreeUri != null) {
        return "已保存到你选择的目录（内部另留一份可分享的副本）"
    }
    if (task.mediaStoreDir != null) {
        return "已保存到系统\"下载\"目录 ${task.mediaStoreDir}（内部另留一份可分享的副本）"
    }
    return task.outputPath
}

/// 拼装失败详情：错误信息 + 输出文件旁 .log 的末尾 4000 字符（与 Dart 一致）。
private fun buildErrorDetail(task: ConvertTask): String {
    var detail = task.error ?: "未知错误"
    val log = File("${task.outputPath}.log")
    if (log.exists()) {
        var content = try {
            log.readText()
        } catch (_: Exception) {
            ""
        }
        // 日志可能非常大，弹窗里只放末尾 4000 字符
        if (content.length > 4000) {
            content = content.substring(content.length - 4000)
        }
        detail = "$detail\n\n―― FFmpeg 日志末尾（完整日志见 ${log.path}）――\n$content"
    }
    return detail
}
