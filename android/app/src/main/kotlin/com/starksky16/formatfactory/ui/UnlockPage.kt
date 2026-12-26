@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.starksky16.formatfactory.ui

import android.widget.Toast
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
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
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
import com.starksky16.formatfactory.data.FileStore
import com.starksky16.formatfactory.data.ManagePermission
import com.starksky16.formatfactory.data.UriFileHelper
import com.starksky16.formatfactory.domain.ConvertSettings
import com.starksky16.formatfactory.domain.ConvertTask
import com.starksky16.formatfactory.domain.MediaKind
import com.starksky16.formatfactory.domain.formatBytes
import com.starksky16.formatfactory.domain.kAllUnlockExtensions
import com.starksky16.formatfactory.domain.kKgmExtensions
import com.starksky16.formatfactory.domain.kKwmExtensions
import com.starksky16.formatfactory.domain.kQmcExtensions
import com.starksky16.formatfactory.domain.unlockExtensionOf
import com.starksky16.formatfactory.service.TaskQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.io.File

/// 按源扩展名显示脱壳名称。
fun unlockLabelFor(ext: String): String = when {
    ext == "ncm" -> "NCM 脱壳"
    ext in kQmcExtensions -> "QMC 脱壳"
    ext == "vpr" -> "VPR 脱壳"
    ext in kKgmExtensions -> "KGM 脱壳"
    ext in kKwmExtensions -> "KWM 脱壳"
    else -> "音乐脱壳"
}

/// 已选中的一个加密音乐文件。
private data class UnlockSelected(
    val path: String,
    val name: String,
    val size: Int,
)

/// 音乐脱壳（选择页）。
/// 勾选 .ncm 后点“加入任务队列”，真正的解密由 TaskQueue 在
/// “转换任务”页执行并同步通知栏 —— 与普通转换完全一致。
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UnlockPage(onDone: (Int) -> Unit, onBack: () -> Unit) {
    val appPrefs: AppPrefs = koinInject()
    val fileStore: FileStore = koinInject()
    val taskQueue: TaskQueue = koinInject()
    val managePermission: ManagePermission = koinInject()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var items by remember { mutableStateOf<List<UnlockSelected>>(emptyList()) }
    var submitting by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var showBrowser by remember { mutableStateOf(false) }
    var pendingAfterGrant by remember { mutableStateOf<(() -> Unit)?>(null) }

    fun showSnack(text: String) {
        scope.launch { snackbarHostState.showSnackbar(text) }
    }

    /// 新文件去重后加入待脱壳列表。
    fun addFresh(fresh: List<UnlockSelected>) {
        val add = fresh.filter { f -> items.none { it.path == f.path } }
        if (add.isEmpty()) return
        items = items + add
    }

    fun addPaths(paths: List<String>) {
        val fresh = mutableListOf<UnlockSelected>()
        for (p in paths) {
            if (items.any { it.path == p }) continue
            val f = File(p)
            val size = try {
                f.length().toInt()
            } catch (_: Exception) {
                0
            }
            fresh.add(UnlockSelected(path = p, name = f.name, size = size))
        }
        addFresh(fresh)
    }

    // 与转换流程一致：系统文件选择器（SAF），MIME 放开后用脱壳扩展名过滤。
    val openDocuments = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        scope.launch {
            try {
                val fresh = mutableListOf<UnlockSelected>()
                for (uri in uris) {
                    val picked = withContext(Dispatchers.IO) {
                        UriFileHelper.copyToCache(context, uri)
                    } ?: continue
                    // 支持双后缀（如 xxx.ncm.mp3）：unlockExtensionOf 从右往左跳过真实容器后缀
                    if (!kAllUnlockExtensions.contains(unlockExtensionOf(picked.name))) continue
                    if (items.any { it.path == picked.path }) continue
                    fresh.add(
                        UnlockSelected(
                            path = picked.path,
                            // 缓存路径带时间戳前缀，展示名用原始文件名
                            name = picked.name,
                            size = picked.sizeBytes,
                        )
                    )
                }
                addFresh(fresh)
            } catch (e: Exception) {
                showSnack("选择文件失败：$e")
            } finally {
                picking = false
            }
        }
    }

    val requestPermission = rememberStoragePermissionRequest { granted ->
        val action = pendingAfterGrant
        pendingAfterGrant = null
        if (granted) {
            action?.invoke()
        } else {
            picking = false
            showSnack("需要\"文件管理权限\"才能浏览文件。请在系统弹窗中开启后重试。")
        }
    }

    fun pick() {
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
                    showSnack("选择文件失败：$e")
                }
            }
        }
    }

    val legacyGate = rememberLegacyStorageGate()

    fun doEnqueueAll(target: String) {
        submitting = true
        scope.launch {
            val now = System.currentTimeMillis()
            val out = withContext(Dispatchers.IO) {
                fileStore.resolve(MediaKind.AUDIO, target)
            }
            val destDir = out.dir

            val tasks = items.map { e ->
                val ext = unlockExtensionOf(e.path)
                ConvertTask(
                    id = TaskQueue.newId(),
                    kind = MediaKind.AUDIO,
                    inputPath = e.path,
                    inputName = e.name,
                    presetId = "unlock_$ext", // 历史重试时据此识别为脱壳任务
                    presetName = unlockLabelFor(ext),
                    settings = ConvertSettings.empty,
                    // 脱壳输出扩展名由原生端判断：这里传“输出目录”，成功后队列会更新为真实文件
                    outputPath = destDir.absolutePath,
                    createdAt = now,
                    unlockFormat = ext,
                    unlockDestDir = destDir.absolutePath,
                    safTreeUri = out.safTreeUri,
                    mediaStoreDir = out.mediaStoreDir,
                )
            }
            taskQueue.enqueue(tasks)
            out.warning?.let { warning ->
                // 页面的 SnackbarHost 会随入队成功被卸载，用 Toast 保证降级提示能看见；
                // 成功数量由首页入队回调里的 Snackbar 统一提示。
                Toast.makeText(
                    context,
                    "$warning；已将 ${tasks.size} 个脱壳任务加入队列",
                    Toast.LENGTH_LONG,
                ).show()
            }
            submitting = false
            onDone(tasks.size)
        }
    }

    /// 把所有待脱壳文件作为任务加入统一队列，返回数量后让首页切到“任务”页。
    fun enqueueAll() {
        if (submitting || items.isEmpty()) return
        val target = appPrefs.settings.value.targetOf(MediaKind.AUDIO)
        legacyGate(target) { doEnqueueAll(target) }
    }

    // 文件管理权限模式：用自建文件浏览器选取。
    if (showBrowser) {
        FileBrowserPage(
            extensions = kAllUnlockExtensions,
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
                title = { Text("音乐脱壳") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (items.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = { pick() },
                        enabled = !submitting,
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
                        onClick = { enqueueAll() },
                        enabled = !submitting,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("加入任务队列 (${items.size})", maxLines = 1)
                    }
                }
            }
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (items.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        Icons.Default.Lock,
                        contentDescription = null,
                        modifier = Modifier.size(72.dp),
                        tint = MaterialTheme.colorScheme.outline,
                    )
                    Spacer(Modifier.height(16.dp))
                    Text("选择加密音乐文件", fontSize = 16.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "支持网易云 .ncm、QQ .qmc/.mflac/.mgg、酷狗 .kgm/.kgma/.vpr、酷我 .kwm（v1）\n" +
                            "还原为原始 flac / mp3 / ogg 等（不转码）\n" +
                            "解密进度会显示在\"任务\"页",
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.outline,
                    )
                    Spacer(Modifier.height(24.dp))
                    Button(onClick = { pick() }, enabled = !picking) {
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
                    items(items, key = { it.path }) { e ->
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
                                    Icon(
                                        Icons.Default.Lock,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    e.name,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "将解密为原始格式 · ${formatBytes(e.size)}",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(
                                onClick = {
                                    if (!submitting) {
                                        items = items.filterNot { it.path == e.path }
                                    }
                                },
                                enabled = !submitting,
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
