@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.starksky16.formatfactory.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.starksky16.formatfactory.data.HistoryRepository
import com.starksky16.formatfactory.domain.MediaKind
import com.starksky16.formatfactory.service.TaskQueue
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/// 应用外壳：底部两个标签页 —— 转换(首页) / 任务。
/// 首页的入口会进入 ConvertFlow，转换入队后自动切到“任务”标签。
/// （迁 Compose 后底部共 4 个标签：转换 / 任务 / 历史 / 设置，与 Dart 版一致。）
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeShell() {
    val taskQueue: TaskQueue = koinInject()
    val history: HistoryRepository = koinInject()
    val tasks by taskQueue.tasks.collectAsState()
    val pending = tasks.count { !it.status.isFinished }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var index by rememberSaveable { mutableIntStateOf(0) }
    // 路由：main / convert:VIDEO / compress / unlock / bili
    var route by rememberSaveable { mutableStateOf("main") }

    // 启动时加载一次转码历史（原 Dart 版由 Riverpod AsyncNotifier 自动触发）
    LaunchedEffect(Unit) { history.refresh() }

    fun showSnack(text: String) {
        scope.launch { snackbarHostState.showSnackbar(text) }
    }

    val addedCallback: (String) -> (Int) -> Unit = { label ->
        { added ->
            route = "main"
            if (added > 0) {
                index = 1
                showSnack("已把 $added 个$label")
            }
        }
    }

    when {
        route.startsWith("convert:") -> {
            val kind = MediaKind.valueOf(route.substringAfter("convert:"))
            BackHandler { route = "main" }
            ConvertFlowPage(
                kind = kind,
                onDone = addedCallback("任务加入队列，正在后台转换"),
                onBack = { route = "main" },
            )
            return
        }
        route == "compress" -> {
            BackHandler { route = "main" }
            CompressionPage(
                onDone = addedCallback("压缩任务加入队列"),
                onBack = { route = "main" },
            )
            return
        }
        route == "unlock" -> {
            BackHandler { route = "main" }
            UnlockPage(
                onDone = addedCallback("脱壳任务加入队列"),
                onBack = { route = "main" },
            )
            return
        }
        route == "bili" -> {
            BackHandler { route = "main" }
            BiliPage(
                onDone = addedCallback("缓存视频加入队列"),
                onBack = { route = "main" },
            )
            return
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when (index) {
                            0 -> "格式工厂"
                            1 -> "转换任务"
                            2 -> "转码历史"
                            else -> "设置"
                        }
                    )
                },
                actions = {
                    if (index == 1) {
                        TextButton(onClick = { taskQueue.clearFinished() }) { Text("清空已完成") }
                    } else if (index == 2) {
                        TextButton(onClick = { scope.launch { history.clearAll() } }) { Text("清空历史") }
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = index == 0,
                    onClick = { index = 0 },
                    icon = { Icon(Icons.Default.Home, contentDescription = null) },
                    label = { Text("转换") },
                )
                NavigationBarItem(
                    selected = index == 1,
                    onClick = { index = 1 },
                    icon = {
                        BadgedBox(badge = {
                            if (pending > 0) Badge { Text("$pending") }
                        }) {
                            Icon(Icons.AutoMirrored.Filled.List, contentDescription = null)
                        }
                    },
                    label = { Text("任务") },
                )
                NavigationBarItem(
                    selected = index == 2,
                    onClick = { index = 2 },
                    icon = { Icon(Icons.Default.DateRange, contentDescription = null) },
                    label = { Text("历史") },
                )
                NavigationBarItem(
                    selected = index == 3,
                    onClick = { index = 3 },
                    icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                    label = { Text("设置") },
                )
            }
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when (index) {
                0 -> HomeView(
                    onConvert = { kind -> route = "convert:${kind.name}" },
                    onOpenUnlock = { route = "unlock" },
                    onOpenBili = { route = "bili" },
                    onOpenCompress = { route = "compress" },
                )
                1 -> TasksPage()
                2 -> HistoryPage()
                else -> SettingsPage()
            }
        }
    }
}

/// 首页：三个媒体类别入口 + 音乐脱壳 / 视频压缩 / B站缓存入口 + 简短说明。
@Composable
private fun HomeView(
    onConvert: (MediaKind) -> Unit,
    onOpenUnlock: () -> Unit,
    onOpenBili: () -> Unit,
    onOpenCompress: () -> Unit,
) {
    // 图标品牌色：深色模式用更亮的变体，避免在深色卡片底上对比度不足
    val colors = if (isSystemInDarkTheme()) listOf(
        Color(0xFF7986CB), // 视频 靛蓝（亮）
        Color(0xFFFF8A65), // 音频 橙（亮）
        Color(0xFF81C784), // 图片 绿（亮）
    ) else listOf(
        Color(0xFF3F51B5), // 视频 靛蓝
        Color(0xFFE65100), // 音频 橙
        Color(0xFF2E7D32), // 图片 绿
    )
    val theme = MaterialTheme
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("把媒体转换成你想要的格式", style = theme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "视频 · 音频 · 图片 三类互转，支持批量与后台队列",
                        style = theme.typography.bodyMedium,
                        color = theme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        items(MediaKind.entries.size) { idx ->
            val kind = MediaKind.entries[idx]
            val color = colors[idx]
            Card(
                modifier = Modifier.fillMaxWidth().clickable { onConvert(kind) },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = when (kind) {
                            MediaKind.VIDEO -> Icons.Default.PlayArrow
                            MediaKind.AUDIO -> Icons.Default.Lock
                            MediaKind.IMAGE -> Icons.Default.Share
                        },
                        contentDescription = null,
                        tint = color,
                        modifier = Modifier.size(28.dp),
                    )
                    Spacer(Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("${kind.label}转换", fontWeight = FontWeight.SemiBold)
                        Text(
                            when (kind) {
                                MediaKind.VIDEO -> "MP4 / MKV / AVI / WebM / GIF 等"
                                MediaKind.AUDIO -> "MP3 / FLAC / WAV / AAC / OGG 等"
                                MediaKind.IMAGE -> "JPG / PNG / WebP / BMP / TIFF 等"
                            },
                            style = theme.typography.bodySmall,
                            color = theme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        item {
            Card(modifier = Modifier.fillMaxWidth().clickable { onOpenUnlock() }) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Default.Lock,
                        contentDescription = null,
                        tint = if (isSystemInDarkTheme()) Color(0xFFFFCA28) else Color(0xFF8D6E00),
                        modifier = Modifier.size(28.dp),
                    )
                    Spacer(Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("音乐脱壳", fontWeight = FontWeight.SemiBold)
                        Text(
                            "网易云 .ncm、QQ .qmc/.mflac/.mgg、酷狗 .kgm/.kgma/.vpr 加密音乐还原为原始格式（不转码）",
                            style = theme.typography.bodySmall,
                            color = theme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        item {
            Card(modifier = Modifier.fillMaxWidth().clickable { onOpenCompress() }) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = if (isSystemInDarkTheme()) Color(0xFF4DB6AC) else Color(0xFF00807D),
                        modifier = Modifier.size(28.dp),
                    )
                    Spacer(Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("视频压缩", fontWeight = FontWeight.SemiBold)
                        Text(
                            "按目标体积精确压缩（两遍编码），输出 MP4；可选裁剪与按每段分钟数分段",
                            style = theme.typography.bodySmall,
                            color = theme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        item {
            Card(modifier = Modifier.fillMaxWidth().clickable { onOpenBili() }) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.List,
                        contentDescription = null,
                        tint = if (isSystemInDarkTheme()) Color(0xFFF48FB1) else Color(0xFFD4688A),
                        modifier = Modifier.size(28.dp),
                    )
                    Spacer(Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("B站缓存转视频", fontWeight = FontWeight.SemiBold)
                        Text(
                            "把客户端缓存下来的 video.m4s + audio.m4s 无损合并成普通 MP4（不转码），可直接分享或用任意播放器打开",
                            style = theme.typography.bodySmall,
                            color = theme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
