@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.starksky16.formatfactory.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.filled.List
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
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.starksky16.formatfactory.data.AppPrefs
import com.starksky16.formatfactory.data.AppSettings
import com.starksky16.formatfactory.data.FileStore
import com.starksky16.formatfactory.domain.ConvertSettings
import com.starksky16.formatfactory.domain.ConvertTask
import com.starksky16.formatfactory.domain.FieldType
import com.starksky16.formatfactory.domain.FormatPreset
import com.starksky16.formatfactory.domain.MediaKind
import com.starksky16.formatfactory.domain.OptionField
import com.starksky16.formatfactory.domain.SettingKey
import com.starksky16.formatfactory.domain.expandSegments
import com.starksky16.formatfactory.domain.presetsFor
import com.starksky16.formatfactory.service.TaskQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

/// 视频预设公共区（裁剪/分段）的 SettingKey，跨预设保留用户输入。
private val kVideoCommonKeys = listOf(
    SettingKey.TRIM_START,
    SettingKey.TRIM_END,
    SettingKey.SEGMENT_MINUTES,
)

/// 转换流程第二步：选择“输出格式 + 参数”，点按钮后把所有文件加入任务队列。
/// 回调给上一页的是成功入队的任务数量。
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ConvertSettingsPage(
    kind: MediaKind,
    files: List<PickedMedia>,
    onDone: (Int) -> Unit,
    onBack: () -> Unit,
) {
    val appPrefs: AppPrefs = koinInject()
    val fileStore: FileStore = koinInject()
    val taskQueue: TaskQueue = koinInject()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val appSettings by appPrefs.settings.collectAsState()

    val presets = remember(kind) { presetsFor(kind) }
    var preset by remember(kind) { mutableStateOf(presets.first()) }
    // 每个参数取各自的初始值（下拉框取第一项，数字框取默认或留空）。
    var values by remember(kind) {
        mutableStateOf(presets.first().fields.associate { it.key to it.initialValue })
    }
    var submitting by remember { mutableStateOf(false) }

    /// 视频的裁剪/分段是跨预设公共参数，[keepCommon] 为真时保留已填内容。
    fun resetDefaults(p: FormatPreset, keepCommon: Boolean) {
        val common = if (keepCommon) {
            values.filter { (key, value) ->
                key in kVideoCommonKeys && value.trim().isNotEmpty()
            }
        } else {
            emptyMap()
        }
        values = common + p.fields.associate { it.key to it.initialValue }
    }

    fun selectPreset(p: FormatPreset) {
        if (p.id == preset.id) return
        preset = p
        resetDefaults(p, keepCommon = true)
    }

    /// 当前输出位置的说明（跟随设置页里的选择）。
    val outputHint = when (appSettings.targetOf(kind)) {
        AppSettings.TARGET_DEFAULT ->
            "保存在手机\"下载\"目录的 FormatExport/${kind.dirName} 下，" +
                "文件管理器里可以直接看到；转换完成后也能在\"任务\"页分享 / 另存到任何位置。"
        AppSettings.TARGET_APP ->
            "保存在应用专属目录（卸载应用时会一起删除）；" +
                "转换完成后可在\"任务\"页把文件分享 / 保存到任何位置。"
        else -> "保存在你设置的目录；转换完成后可在\"任务\"页分享 / 另存。"
    }

    val legacyGate = rememberLegacyStorageGate()

    fun doSubmit() {
        submitting = true
        scope.launch {
            val tasks = mutableListOf<ConvertTask>()
            val now = System.currentTimeMillis()
            val settings = ConvertSettings(values)
            val outExt = preset.outExt(settings)
            // 输出目标：默认目录 Download/FormatExport / 应用专属目录 / 用户自选目录
            val target = appPrefs.settings.value.targetOf(kind)
            var warning: String? = null
            // 同批任务的批内去重：多个同名文件入队时路径一次性生成，防止撞车
            val claimed = mutableSetOf<String>()
            for (f in files) {
                val plan = withContext(Dispatchers.IO) {
                    fileStore.plan(kind, f.name, outExt, target, claimed)
                }
                if (warning == null) warning = plan.warning
                val base = ConvertTask(
                    id = TaskQueue.newId(),
                    kind = kind,
                    inputPath = f.path,
                    inputName = f.name,
                    presetId = preset.id,
                    presetName = preset.name,
                    settings = settings,
                    outputPath = plan.path,
                    createdAt = now,
                    safTreeUri = plan.safTreeUri,
                    mediaStoreDir = plan.mediaStoreDir,
                    inputDurationSeconds = f.info?.durationSeconds,
                    inputBytes = f.sizeBytes,
                    inputHasAttachedPic = f.info?.hasAttachedPic ?: false,
                )
                // 填了分段（segmentMinutes）：入队即展开成 N 个带各自裁剪边界的任务
                tasks.addAll(expandSegments(base))
            }
            warning?.let { msg ->
                // 页面的 SnackbarHost 会随入队成功被卸载，用 Toast 保证降级提示能看见
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }
            taskQueue.enqueue(tasks)
            submitting = false
            onDone(tasks.size)
        }
    }

    fun submit() {
        if (submitting) return
        val target = appPrefs.settings.value.targetOf(kind)
        legacyGate(target) { doSubmit() }
    }

    BackHandler(onBack = onBack)

    val fileOutExt = preset.outExt(ConvertSettings(values)).uppercase()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("选择输出格式") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
        bottomBar = {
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
                    Text("开始转换 ${files.size} 个文件")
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
            SectionTitle("输出格式")
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                presets.forEach { p ->
                    FilterChip(
                        selected = p.id == preset.id,
                        onClick = { selectPreset(p) },
                        label = { Text(p.name) },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                preset.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (preset.fields.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                SectionTitle("参数")
                preset.fields.forEach { field ->
                    // key 里带上预设与参数名，切换格式时强制重建、避免残留旧值
                    key(preset.id, field.key) {
                        OptionFieldEditor(
                            field = field,
                            value = values[field.key] ?: field.initialValue,
                            onValueChange = { v ->
                                values = values + (field.key to v)
                            },
                        )
                    }
                }
            }
            if (kind == MediaKind.VIDEO) {
                Spacer(Modifier.height(16.dp))
                SectionTitle("裁剪 / 分段（可选）")
                VideoCommonCard(
                    values = values,
                    onValueChange = { key, v -> values = values + (key to v) },
                )
            }
            Spacer(Modifier.height(16.dp))
            SectionTitle("待转换文件（${files.size} 个）")
            FileSummaryCard(files = files, outExt = fileOutExt)
            Spacer(Modifier.height(16.dp))
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.Info, contentDescription = null)
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text("输出到哪里？")
                        Text(
                            outputHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

/// 按字段类型渲染：下拉框 / 数字输入框，并在下方显示用途说明。
@Composable
private fun OptionFieldEditor(
    field: OptionField,
    value: String,
    onValueChange: (String) -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
    ) {
        Column(
            modifier = Modifier.padding(start = 12.dp, top = 4.dp, end = 12.dp, bottom = 10.dp),
        ) {
            when (field.type) {
                FieldType.CHOICE -> {
                    var expanded by remember { mutableStateOf(false) }
                    Text(
                        field.label,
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
                                value,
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
                            field.options.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(option) },
                                    onClick = {
                                        expanded = false
                                        onValueChange(option)
                                    },
                                )
                            }
                        }
                    }
                }
                FieldType.NUMBER -> {
                    val unitText = field.unit
                    OutlinedTextField(
                        value = value,
                        onValueChange = { v -> onValueChange(v.filter { it.isDigit() }) },
                        label = { Text(field.label) },
                        placeholder = { Text("留空 = 自动") },
                        suffix = if (!unitText.isNullOrEmpty()) {
                            { Text(unitText.orEmpty()) }
                        } else {
                            null
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            if (field.help != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    field.help,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
        }
    }
}

/// 视频预设公共区：裁剪起止 + 分段分钟。
/// 裁剪 = `-ss` 输入级 seek；“仅换容器”不重编码，按关键帧粗切（起点可能略偏）。
@Composable
private fun VideoCommonCard(
    values: Map<SettingKey, String>,
    onValueChange: (SettingKey, String) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(start = 12.dp, top = 4.dp, end = 12.dp, bottom = 10.dp),
        ) {
            OutlinedTextField(
                value = values[SettingKey.TRIM_START] ?: "",
                onValueChange = { v -> onValueChange(SettingKey.TRIM_START, v.trim()) },
                label = { Text("裁剪开始时间") },
                placeholder = { Text("如 1:23:45 / 12:34 / 90，留空 = 从头") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = values[SettingKey.TRIM_END] ?: "",
                onValueChange = { v -> onValueChange(SettingKey.TRIM_END, v.trim()) },
                label = { Text("裁剪结束时间") },
                placeholder = { Text("留空 = 到结尾") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = values[SettingKey.SEGMENT_MINUTES] ?: "",
                onValueChange = { v ->
                    onValueChange(SettingKey.SEGMENT_MINUTES, v.filter { it.isDigit() })
                },
                label = { Text("分段：每段时长（分钟）") },
                placeholder = { Text("留空 = 不分段") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "分段会拆成多个任务（输出名带 _part 序号）。" +
                    "\"仅换容器\"不重新编码，裁剪/分段按关键帧粗切、起点可能略偏；" +
                    "其余格式为精确切割。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
            )
        }
    }
}

@Composable
private fun FileSummaryCard(files: List<PickedMedia>, outExt: String) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            files.forEach { f ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.List,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            f.name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "→ $outExt",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
