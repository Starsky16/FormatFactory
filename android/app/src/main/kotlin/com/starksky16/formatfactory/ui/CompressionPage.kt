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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.starksky16.formatfactory.data.AppPrefs
import com.starksky16.formatfactory.data.FileStore
import com.starksky16.formatfactory.data.ManagePermission
import com.starksky16.formatfactory.data.MediaProbe
import com.starksky16.formatfactory.data.UriFileHelper
import com.starksky16.formatfactory.domain.ConvertSettings
import com.starksky16.formatfactory.domain.ConvertTask
import com.starksky16.formatfactory.domain.FfmpegEngine
import com.starksky16.formatfactory.domain.MediaKind
import com.starksky16.formatfactory.domain.SettingKey
import com.starksky16.formatfactory.domain.calcBitrates
import com.starksky16.formatfactory.domain.defaultTargetMB
import com.starksky16.formatfactory.domain.effectiveDuration
import com.starksky16.formatfactory.domain.expandSegments
import com.starksky16.formatfactory.domain.formatBytes
import com.starksky16.formatfactory.service.TaskQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.io.File

/// 分辨率上限选项（与 Dart 页内常量一致）。
private val kResolutionCaps = listOf("原始尺寸", "1080p", "720p", "480p")

/// 帧率上限选项：值 -> 展示文字。
private val kFpsCaps = listOf(
    "" to "不限",
    "30" to "30 fps",
    "24" to "24 fps",
)

/// 视频压缩：按目标体积两遍编码压成 MP4。
/// 多选时目标体积为“每文件”统一值；可选裁剪与分段（分段入队即展开成多任务）。
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompressionPage(onDone: (Int) -> Unit, onBack: () -> Unit) {
    val appPrefs: AppPrefs = koinInject()
    val fileStore: FileStore = koinInject()
    val taskQueue: TaskQueue = koinInject()
    val managePermission: ManagePermission = koinInject()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var files by remember { mutableStateOf<List<PickedMedia>>(emptyList()) }
    var targetText by remember { mutableStateOf("") }
    var trimStartText by remember { mutableStateOf("") }
    var trimEndText by remember { mutableStateOf("") }
    var segmentText by remember { mutableStateOf("") }
    var resolutionCap by remember { mutableStateOf("原始尺寸") }
    var fpsCap by remember { mutableStateOf("") }

    // 处理方式：'transcode' = 精确压缩（重编码）；'remux' = 仅换容器
    // （不重编码，分段/裁剪按关键帧粗切，秒级完成）。
    var mode by remember { mutableStateOf("transcode") }
    var picking by remember { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    var advancedExpanded by remember { mutableStateOf(false) }
    var showBrowser by remember { mutableStateOf(false) }
    var pendingAfterGrant by remember { mutableStateOf<(() -> Unit)?>(null) }

    fun showSnack(text: String) {
        scope.launch { snackbarHostState.showSnackbar(text) }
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
        )
    }

    /// 加入一批待压缩文件（去重）、提示大文件、预填目标体积并逐个探测。
    suspend fun addPicked(fresh: List<PickedMedia>) {
        val add = fresh.filter { f -> files.none { it.path == f.path } }
        if (add.isEmpty()) return
        files = files + add
        hintBigFiles(add)
        // 默认目标体积：第一个文件体积的 40%（多选时按“每文件”统一值）
        if (targetText.trim().isEmpty()) {
            defaultTargetMB(files.first().sizeBytes)?.let { targetText = it.toString() }
        }
        for (m in add) {
            val info = withContext(Dispatchers.IO) { MediaProbe.probe(m.path) }
            files = files.map {
                if (it.path == m.path) it.copy(info = info, probing = false) else it
            }
        }
    }

    /// 内建文件浏览器选中的路径 → 转成 PickedMedia 后加入。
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
        scope.launch { addPicked(fresh) }
    }

    // 方式一：系统文件选择器（SAF），MIME 放开后用扩展名过滤。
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
                    if (!kVideoExtensions.contains(UriFileHelper.extensionOf(picked.name))) continue
                    if (files.any { it.path == picked.path }) continue
                    fresh.add(PickedMedia(picked.path, picked.name, picked.sizeBytes))
                }
                addPicked(fresh)
            } catch (e: Exception) {
                showSnack("打开文件选择器失败：$e")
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

    val legacyGate = rememberLegacyStorageGate()

    fun doSubmit(isRemux: Boolean, targetMB: Int?, target: String) {
        submitting = true
        scope.launch {
            val targetMBValue = targetMB ?: 0
            // 入队前校验：压缩模式按（裁剪后）时长算码率，目标过小直接拦下
            if (mode == "transcode") {
                for (f in files) {
                    val dur = effectiveDuration(
                        f.info?.durationSeconds ?: 0.0,
                        trimStartText,
                        trimEndText,
                    )
                    if (calcBitrates(targetMBValue * 1024 * 1024, dur) == null) {
                        submitting = false
                        snackbarHostState.showSnackbar(
                            "「${f.name}」按目标体积算出的画面码率太低（目标过小或时长过长），" +
                                "建议调大目标体积或降低分辨率/帧率上限。",
                        )
                        return@launch
                    }
                }
            }

            val tasks = mutableListOf<ConvertTask>()
            val now = System.currentTimeMillis()
            val claimed = mutableSetOf<String>()
            var warning: String? = null
            for (f in files) {
                val plan = withContext(Dispatchers.IO) {
                    fileStore.plan(MediaKind.VIDEO, f.name, "mp4", target, claimed)
                }
                if (warning == null) warning = plan.warning
                val values = mutableMapOf<SettingKey, String>()
                // 压缩模式才带体积/分辨率/帧率；remux 只有裁剪与分段
                if (!isRemux) {
                    values[SettingKey.TARGET_VOLUME_MB] = targetMBValue.toString()
                    values[SettingKey.RESOLUTION_CAP] = resolutionCap
                    if (fpsCap.isNotEmpty()) values[SettingKey.FPS_CAP] = fpsCap
                }
                if (trimStartText.trim().isNotEmpty()) {
                    values[SettingKey.TRIM_START] = trimStartText.trim()
                }
                if (trimEndText.trim().isNotEmpty()) {
                    values[SettingKey.TRIM_END] = trimEndText.trim()
                }
                if (segmentText.trim().isNotEmpty()) {
                    values[SettingKey.SEGMENT_MINUTES] = segmentText.trim()
                }
                val base = ConvertTask(
                    id = TaskQueue.newId(),
                    kind = MediaKind.VIDEO,
                    inputPath = f.path,
                    inputName = f.name,
                    // remux = 复用转换页“仅换容器”预设（-c copy，关键帧粗切秒级完成）
                    presetId = if (isRemux) "video_remux" else FfmpegEngine.COMPRESS_PRESET_ID,
                    presetName = if (isRemux) "仅换容器" else "视频压缩",
                    settings = ConvertSettings(values),
                    outputPath = plan.path,
                    createdAt = now,
                    safTreeUri = plan.safTreeUri,
                    mediaStoreDir = plan.mediaStoreDir,
                    inputDurationSeconds = f.info?.durationSeconds,
                    inputBytes = f.sizeBytes,
                )
                // 填了分段：入队即展开成 N 个任务（每段独立裁剪边界与目标体积）
                tasks.addAll(expandSegments(base))
            }
            submitting = false
            warning?.let { msg ->
                // 页面的 SnackbarHost 会随入队成功被卸载，用 Toast 保证降级提示能看见
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }
            taskQueue.enqueue(tasks)
            onDone(tasks.size)
        }
    }

    fun submit() {
        if (files.isEmpty() || submitting) return
        val isRemux = mode == "remux"
        val targetMB = targetText.trim().toIntOrNull()
        if (!isRemux && (targetMB == null || targetMB <= 0)) {
            showSnack("请填写目标体积（MB）")
            return
        }
        val target = appPrefs.settings.value.targetOf(MediaKind.VIDEO)
        legacyGate(target) { doSubmit(isRemux, targetMB, target) }
    }

    // 方式二：文件管理权限 + 自建文件浏览器。
    if (showBrowser) {
        FileBrowserPage(
            extensions = kVideoExtensions,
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
                title = { Text("视频压缩") },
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
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 12.dp),
                ) {
                    Button(
                        onClick = { submit() },
                        enabled = !submitting,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("开始压缩 ${files.size} 个文件")
                    }
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            Text(
                "按目标体积压缩，输出 MP4（H.264 + AAC），压完可直接发微信。" +
                    "默认硬件加速编码（快 5~10 倍，体积略有偏差），不支持或失败时" +
                    "自动回退两遍软编精确命中目标体积。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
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
                Text(if (files.isEmpty()) "选择视频" else "继续添加")
            }
            Spacer(Modifier.height(8.dp))
            files.forEach { m ->
                val subtitle = buildString {
                    append(formatBytes(m.sizeBytes))
                    append(" · ")
                    when {
                        m.probing -> append("读取信息中…")
                        m.info == null -> append("⚠ 无法识别")
                        else -> append(m.info.durationText)
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            m.name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            subtitle,
                            maxLines = 1,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(
                        onClick = { files = files.filterNot { it.path == m.path } },
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "移除")
                    }
                }
            }
            if (files.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = mode == "transcode",
                        onClick = { mode = "transcode" },
                        label = { Text("精确压缩") },
                    )
                    FilterChip(
                        selected = mode == "remux",
                        onClick = { mode = "remux" },
                        label = { Text("仅换容器") },
                    )
                }
                Text(
                    if (mode == "remux") {
                        "不重新编码，分段/裁剪按关键帧粗切（起点可能略偏），秒级完成。"
                    } else {
                        "按目标体积重编码，压完体积接近你填的值。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(top = 6.dp, bottom = 4.dp),
                )
                if (mode == "transcode") {
                    OutlinedTextField(
                        value = targetText,
                        onValueChange = { v -> targetText = v.filter { it.isDigit() } },
                        label = { Text("目标体积（每文件）") },
                        suffix = { Text("MB") },
                        placeholder = { Text("压到多少 MB") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(12.dp))
                    DropdownField(
                        label = "分辨率上限",
                        selectedLabel = resolutionCap,
                        options = kResolutionCaps.map { it to it },
                        onSelect = { resolutionCap = it },
                    )
                    Spacer(Modifier.height(12.dp))
                    DropdownField(
                        label = "帧率上限",
                        selectedLabel = kFpsCaps.firstOrNull { it.first == fpsCap }?.second ?: "不限",
                        options = kFpsCaps,
                        onSelect = { fpsCap = it },
                    )
                    Spacer(Modifier.height(4.dp))
                }
                // 折叠区：裁剪起止 + 分段分钟。
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { advancedExpanded = !advancedExpanded }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("裁剪 / 分段（可选）")
                                Text(
                                    "不填 = 整个视频、不分段",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Icon(
                                if (advancedExpanded) {
                                    Icons.Default.KeyboardArrowUp
                                } else {
                                    Icons.Default.KeyboardArrowDown
                                },
                                contentDescription = null,
                            )
                        }
                        if (advancedExpanded) {
                            Column(
                                modifier = Modifier.padding(
                                    start = 12.dp,
                                    end = 12.dp,
                                    bottom = 8.dp,
                                ),
                            ) {
                                OutlinedTextField(
                                    value = trimStartText,
                                    onValueChange = { trimStartText = it },
                                    label = { Text("开始时间") },
                                    placeholder = { Text("如 1:23:45 / 12:34 / 90") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Spacer(Modifier.height(12.dp))
                                OutlinedTextField(
                                    value = trimEndText,
                                    onValueChange = { trimEndText = it },
                                    label = { Text("结束时间") },
                                    placeholder = { Text("留空 = 到结尾") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Spacer(Modifier.height(12.dp))
                                OutlinedTextField(
                                    value = segmentText,
                                    onValueChange = { v -> segmentText = v.filter { it.isDigit() } },
                                    label = { Text("分段：每段时长（分钟）") },
                                    placeholder = { Text("留空 = 不分段") },
                                    supportingText = { Text("分段会自动拆成多个任务，每段均分目标体积") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/// 带标签的下拉选择：Box + OutlinedButton + DropdownMenu（不依赖实验性 ExposedDropdownMenuBox）。
@Composable
private fun DropdownField(
    label: String,
    selectedLabel: String,
    options: List<Pair<String, String>>,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Box(modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { expanded = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    selectedLabel,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = null)
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
            ) {
                options.forEach { (value, text) ->
                    DropdownMenuItem(
                        text = { Text(text) },
                        onClick = {
                            expanded = false
                            onSelect(value)
                        },
                    )
                }
            }
        }
    }
}
