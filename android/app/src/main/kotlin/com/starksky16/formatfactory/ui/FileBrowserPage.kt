@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.starksky16.formatfactory.ui

import android.content.Context
import androidx.core.content.edit
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.starksky16.formatfactory.domain.formatBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/// “文件管理权限”读取方式下的自建文件浏览器。
/// 允许在目录间跳转、多选支持格式的文件，确定后把选中文件的路径回调回上一页。
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileBrowserPage(
    extensions: List<String>,
    pickDirectory: Boolean = false,
    initialPath: String? = null,
    title: String? = null,
    onDone: (List<String>) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    // 当前目录（打开时按 initialPath 定位）
    var currentPath by remember { mutableStateOf(initialPath ?: kPrimaryRoot) }
    val stack = remember { mutableStateListOf<String>() }
    var selectedPaths by remember { mutableStateOf(setOf<String>()) }

    // ===== 搜索状态 =====
    var searching by remember { mutableStateOf(false) }
    var searchingNow by remember { mutableStateOf(false) }
    val searchState = rememberTextFieldState()
    var keyword by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf(listOf<SearchHit>()) }
    val focusRequester = remember { FocusRequester() }

    // ===== 目录内容 =====
    var entries by remember { mutableStateOf(listOf<BrowserEntry>()) }
    var rootDirs by remember { mutableStateOf(listOf<String>()) }
    var listing by remember { mutableStateOf(false) }
    var listError by remember { mutableStateOf<String?>(null) }

    // ===== 书签状态 =====
    // 旧 Flutter 版书签以 FlutterSharedPreferences 的 ArrayList 内部格式保存，
    // Android SharedPreferences 读不出；这里用独立 prefs（key "bookmarks"），旧书签不继承。
    val prefs = remember {
        context.getSharedPreferences("format_factory_file_browser", Context.MODE_PRIVATE)
    }
    var bookmarks by remember { mutableStateOf(listOf<String>()) }
    var showBookmarks by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        bookmarks = (prefs.getStringSet("bookmarks", emptySet()) ?: emptySet()).toList()
    }

    // 进入搜索时自动聚焦输入框
    LaunchedEffect(searching) {
        if (searching) {
            runCatching { focusRequester.requestFocus() }
        }
    }

    // 加载当前目录内容（IO 线程）
    LaunchedEffect(currentPath) {
        val path = currentPath
        listing = true
        listError = null
        if (path == kStorageRoot) {
            rootDirs = withContext(Dispatchers.IO) {
                try {
                    listChildren(File(kStorageRoot))
                        .filter { it.isDirectory }
                        .map { it.absolutePath }
                } catch (_: Exception) {
                    emptyList()
                }
            }
            entries = emptyList()
            listing = false
            return@LaunchedEffect
        }
        val result = withContext(Dispatchers.IO) {
            runCatching {
                listChildren(File(path)).map { f ->
                    BrowserEntry(
                        path = f.path,
                        name = f.name,
                        isDir = f.isDirectory,
                        sizeBytes = if (f.isFile) {
                            try {
                                f.length()
                            } catch (_: Exception) {
                                0L
                            }
                        } else {
                            0L
                        },
                    )
                }
            }
        }
        result.fold(
            onSuccess = { list ->
                entries = list
                listError = null
            },
            onFailure = { e ->
                entries = emptyList()
                listError = "无法读取该目录（可能没有访问权限或目录已不可用）：\n$e\n\n" +
                    "请确认已开启\"文件管理权限\"，再返回上一级目录重试。\n" +
                    "若权限已开启仍报错（尤其刚在系统设置里授权过），" +
                    "请完全退出本应用（从最近任务里划掉）后重新打开。"
            },
        )
        listing = false
    }

    fun persistBookmarks(list: List<String>) {
        prefs.edit { putStringSet("bookmarks", list.toSet()) }
    }

    /// 收藏/取消收藏某个目录。
    fun toggleBookmark(path: String) {
        bookmarks = if (bookmarks.contains(path)) bookmarks - path else bookmarks + path
        persistBookmarks(bookmarks)
    }

    fun removeBookmark(path: String) {
        bookmarks = bookmarks - path
        persistBookmarks(bookmarks)
    }

    /// 进入子目录（把当前目录压栈，便于返回）
    fun enterDir(path: String) {
        stack.add(currentPath)
        currentPath = path
    }

    /// 返回上级：主存储 → 分区选择；更深目录 → 上一级
    fun goUp() {
        if (currentPath == kStorageRoot) return
        if (currentPath == kPrimaryRoot) {
            stack.clear()
            currentPath = kStorageRoot
            return
        }
        if (stack.isEmpty()) {
            // 用 initialPath 直接打开时没有历史栈：退回主存储，避免崩溃
            currentPath = kPrimaryRoot
            return
        }
        currentPath = stack.removeAt(stack.lastIndex)
    }

    /// 直接跳到一个目录（清空导航历史，退出搜索）。
    fun jumpTo(path: String) {
        searching = false
        searchingNow = false
        keyword = ""
        hits = emptyList()
        searchState.setTextAndPlaceCursorAtEnd("")
        stack.clear()
        currentPath = path
    }

    /// 当前目录的短标签，用于“选择此目录”按钮。
    fun currentLabel(): String {
        if (currentPath == kStorageRoot) return "分区列表"
        if (currentPath == kPrimaryRoot) return "主存储"
        val parts = currentPath.split('/').filter { it.isNotEmpty() }
        if (parts.size >= 2) return "${parts[parts.size - 2]}/${parts.last()}"
        return currentPath
    }

    fun toggleSelection(path: String) {
        selectedPaths = if (selectedPaths.contains(path)) {
            selectedPaths - path
        } else {
            selectedPaths + path
        }
    }

    /// 全选当前可见的可转换文件（目录模式=当前目录文件；搜索模式=搜索结果文件）。
    fun selectAllVisible() {
        if (searching) {
            selectedPaths = selectedPaths + hits.filter { !it.isDir }.map { it.path }
            return
        }
        selectedPaths = selectedPaths + entries
            .filter { !it.isDir && matchesExtension(it.path, extensions) }
            .map { it.path }
    }

    // ===== 搜索 =====

    fun startSearch() {
        searching = true
        searchingNow = false
        keyword = ""
        hits = emptyList()
        searchState.setTextAndPlaceCursorAtEnd("")
    }

    fun exitSearch() {
        searching = false
        searchingNow = false
        keyword = ""
        hits = emptyList()
        searchState.setTextAndPlaceCursorAtEnd("")
    }

    fun runSearch() {
        val kw = searchState.text.toString().trim()
        if (kw.isEmpty()) {
            scope.launch {
                snackbarHostState.showSnackbar("请输入要搜索的关键字")
            }
            return
        }
        val kwLower = kw.lowercase()
        val baseDir = File(currentPath)
        keyword = kwLower
        searchingNow = true
        hits = emptyList()
        scope.launch {
            val out = mutableListOf<SearchHit>()
            withContext(Dispatchers.IO) {
                collectHits(baseDir, 0, kwLower, out, extensions)
            }
            searchingNow = false
            hits = out.toList()
        }
    }

    // 页面自己的返回处理先登记；书签面板打开时后登记的 sheet 返回处理优先
    BackHandler(onBack = onBack)

    // 内建文件浏览器（B站缓存选目录等入口用）
    if (showBookmarks) {
        ModalBottomSheet(onDismissRequest = { showBookmarks = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState()),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { toggleBookmark(currentPath) }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.Star, contentDescription = null)
                    Spacer(Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("收藏当前目录")
                        Text(
                            currentPath,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { toggleBookmark(currentPath) }) {
                        Icon(
                            Icons.Default.Star,
                            contentDescription = if (bookmarks.contains(currentPath)) "取消收藏" else "收藏",
                            tint = if (bookmarks.contains(currentPath)) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                LocalContentColor.current
                            },
                        )
                    }
                }
                HorizontalDivider()
                Text(
                    "快捷位置",
                    modifier = Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.titleSmall,
                )
                kQuickPlaces.forEach { qp ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                showBookmarks = false
                                jumpTo(qp.path)
                            }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.AutoMirrored.Filled.List, contentDescription = null)
                        Spacer(Modifier.width(16.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(qp.label)
                            Text(
                                qp.path,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                HorizontalDivider()
                Text(
                    "我的书签",
                    modifier = Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.titleSmall,
                )
                if (bookmarks.isEmpty()) {
                    Text(
                        "还没有书签：浏览到喜欢的目录后点\"收藏当前目录\"即可",
                        modifier = Modifier.padding(16.dp),
                    )
                } else {
                    bookmarks.forEach { b ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    showBookmarks = false
                                    jumpTo(b)
                                }
                                .padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Default.Star, contentDescription = null)
                            Spacer(Modifier.width(16.dp))
                            Text(
                                b,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            IconButton(onClick = { removeBookmark(b) }) {
                                Icon(Icons.Default.Delete, contentDescription = "删除书签")
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    Scaffold(
        topBar = {
            if (searching) {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = { exitSearch() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "退出搜索")
                        }
                    },
                    title = {
                        BasicTextField(
                            state = searchState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester),
                            lineLimits = TextFieldLineLimits.SingleLine,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            onKeyboardAction = {
                                runSearch()
                            },
                            decorator = { innerTextField ->
                                Box {
                                    if (searchState.text.isEmpty()) {
                                        Text(
                                            "在当前目录及子目录中搜索…",
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    innerTextField()
                                }
                            },
                        )
                    },
                    actions = {
                        IconButton(onClick = { runSearch() }) {
                            Icon(Icons.Default.Search, contentDescription = "搜索")
                        }
                    },
                )
            } else {
                val barTitle = when {
                    currentPath == kStorageRoot -> "选择分区"
                    title != null -> title
                    currentPath == kPrimaryRoot -> "主存储 (emulated/0)"
                    else -> currentPath.substringAfterLast('/')
                }
                TopAppBar(
                    title = {
                        Text(barTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    navigationIcon = {
                        IconButton(
                            onClick = {
                                if (currentPath == kStorageRoot) onBack() else goUp()
                            },
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = if (currentPath == kStorageRoot) "返回" else "返回上级",
                            )
                        }
                    },
                    actions = {
                        // 选目录模式不需要搜索文件
                        if (!pickDirectory) {
                            IconButton(onClick = { startSearch() }) {
                                Icon(Icons.Default.Search, contentDescription = "搜索文件")
                            }
                        }
                        IconButton(onClick = { showBookmarks = true }) {
                            Icon(
                                Icons.Default.Star,
                                contentDescription = "书签与快捷位置",
                                tint = if (bookmarks.contains(currentPath)) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    LocalContentColor.current
                                },
                            )
                        }
                    },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (pickDirectory) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 12.dp),
                ) {
                    Button(
                        onClick = { onDone(listOf(currentPath)) },
                        enabled = currentPath != kStorageRoot,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            Icons.Default.Check,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "选择此目录 · ${currentLabel()}",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = { selectAllVisible() },
                            enabled = !(currentPath == kStorageRoot && !searching),
                        ) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("全选")
                        }
                        TextButton(
                            onClick = { selectedPaths = emptySet() },
                            enabled = selectedPaths.isNotEmpty(),
                        ) {
                            Icon(
                                Icons.Default.Clear,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("清除")
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = { onDone(selectedPaths.toList()) },
                            enabled = selectedPaths.isNotEmpty(),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "确定添加 (${selectedPaths.size})",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when {
                searching -> BrowserSearchView(
                    searchingNow = searchingNow,
                    keyword = keyword,
                    hits = hits,
                    selected = selectedPaths,
                    onEnterDir = { path ->
                        enterDir(path)
                        exitSearch()
                    },
                    onToggle = { path -> toggleSelection(path) },
                )
                listing -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
                currentPath == kStorageRoot -> BrowserRootView(
                    rootDirs = rootDirs,
                    onEnter = { path -> enterDir(path) },
                )
                listError != null -> BrowserHintText(
                    text = listError.orEmpty(),
                    color = MaterialTheme.colorScheme.error,
                )
                else -> BrowserFileListView(
                    currentPath = currentPath,
                    entries = entries,
                    extensions = extensions,
                    pickDirectory = pickDirectory,
                    selected = selectedPaths,
                    onEnterDir = { path -> enterDir(path) },
                    onToggle = { path -> toggleSelection(path) },
                )
            }
        }
    }
}

/// 当前目录的条目。
private data class BrowserEntry(
    val path: String,
    val name: String,
    val isDir: Boolean,
    val sizeBytes: Long,
)

/// 搜索命中项。
private data class SearchHit(
    val isDir: Boolean,
    val path: String,
    val name: String,
)

/// 常用快捷位置。
private data class QuickPlace(val label: String, val path: String)

private const val kStorageRoot = "/storage"
private const val kPrimaryRoot = "/storage/emulated/0"

private val kQuickPlaces = listOf(
    QuickPlace("分区列表", "/storage"),
    QuickPlace("主存储", "/storage/emulated/0"),
    QuickPlace("下载 Download", "/storage/emulated/0/Download"),
    QuickPlace("图片 DCIM", "/storage/emulated/0/DCIM"),
    QuickPlace("图片 Pictures", "/storage/emulated/0/Pictures"),
    QuickPlace("音乐 Music", "/storage/emulated/0/Music"),
    QuickPlace("影片 Movies", "/storage/emulated/0/Movies"),
)

/// 扩展名匹配（小写、不带点）；支持双后缀（末段不中再查倒数第二段，如 xxx.kgm.flac）。
private fun matchesExtension(pathOrName: String, extensions: List<String>): Boolean {
    val base = if (pathOrName.contains('/')) pathOrName.substringAfterLast('/') else pathOrName
    val parts = base.split('.')
    if (parts.size < 2) return false
    // 末段（真实容器后缀）命中即通过
    if (extensions.contains(parts.last().lowercase())) return true
    // 双后缀：末段不中再查倒数第二段
    if (parts.size >= 3 && extensions.contains(parts[parts.size - 2].lowercase())) return true
    return false
}

/// 列目录；读不到（不存在 / 无权限）按 Dart Directory.list 的行为抛异常，交给界面提示。
private fun listChildren(dir: File): List<File> {
    val files = dir.listFiles() ?: throw IllegalStateException("无法读取目录：${dir.path}")
    return files.toList()
}

/// 递归搜索：当前目录往下最多 3 层、最多 800 条结果，避免卡顿。
private fun collectHits(
    dir: File,
    depth: Int,
    kw: String,
    out: MutableList<SearchHit>,
    extensions: List<String>,
) {
    if (depth > 3 || out.size >= 800) return
    val children = try {
        dir.listFiles()
    } catch (_: Exception) {
        null
    } ?: return // 无权限目录直接跳过
    for (e in children) {
        if (out.size >= 800) return
        val name = e.name
        val matched = name.lowercase().contains(kw)
        if (e.isDirectory) {
            if (matched) {
                out.add(SearchHit(isDir = true, path = e.path, name = name))
            }
            collectHits(e, depth + 1, kw, out, extensions)
        } else if (e.isFile) {
            if (matched && matchesExtension(e.path, extensions)) {
                out.add(SearchHit(isDir = false, path = e.path, name = name))
            }
        }
    }
}

@Composable
private fun BrowserHintText(text: String, color: Color) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, textAlign = TextAlign.Center, color = color)
    }
}

/// 可点击的一行（图标 + 标题 + 可选副标题），替代 M3 的带 onClick ListItem。
@Composable
private fun BrowserClickableRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null)
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Text(
                    subtitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/// 根目录：列出主存储与其它顶层目录。
@Composable
private fun BrowserRootView(
    rootDirs: List<String>,
    onEnter: (String) -> Unit,
) {
    if (rootDirs.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text("未找到可访问的存储目录")
        }
        return
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        Text(
            "快捷进入主存储，或选择其它分区（可多选文件）",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(12.dp),
        )
        BrowserClickableRow(
            icon = Icons.AutoMirrored.Filled.List,
            title = "主存储 · /storage/emulated/0",
            subtitle = "照片 / 下载 / Music 等默认目录",
            onClick = { onEnter(kPrimaryRoot) },
        )
        rootDirs.forEach { path ->
            if (path != "/storage/emulated") {
                BrowserClickableRow(
                    icon = Icons.AutoMirrored.Filled.List,
                    title = path,
                    subtitle = null,
                    onClick = { onEnter(path) },
                )
            }
        }
    }
}

/// 普通目录列表：只列目录 + 扩展名匹配的文件。
@Composable
private fun BrowserFileListView(
    currentPath: String,
    entries: List<BrowserEntry>,
    extensions: List<String>,
    pickDirectory: Boolean,
    selected: Set<String>,
    onEnterDir: (String) -> Unit,
    onToggle: (String) -> Unit,
) {
    val dirs = entries.filter { it.isDir }.sortedBy { it.path }
    val files = if (pickDirectory) {
        emptyList()
    } else {
        entries.filter { !it.isDir && matchesExtension(it.path, extensions) }
            .sortedBy { it.path }
    }
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        item {
            Text(
                currentPath,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 4.dp),
            )
        }
        items(dirs, key = { "d:${it.path}" }) { d ->
            BrowserClickableRow(
                icon = Icons.AutoMirrored.Filled.List,
                title = d.name,
                subtitle = null,
                onClick = { onEnterDir(d.path) },
            )
        }
        items(files, key = { "f:${it.path}" }) { f ->
            val isSelected = selected.contains(f.path)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggle(f.path) }
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.List,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        f.name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        formatBytes(f.sizeBytes.toInt()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = { onToggle(f.path) },
                )
            }
        }
        if (dirs.isEmpty() && files.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (pickDirectory) {
                            "此目录没有子目录：可直接用下方按钮选择当前目录"
                        } else {
                            "此目录没有可转换的文件"
                        },
                    )
                }
            }
        }
    }
}

/// 搜索结果：目录可进入，文件可勾选。
@Composable
private fun BrowserSearchView(
    searchingNow: Boolean,
    keyword: String,
    hits: List<SearchHit>,
    selected: Set<String>,
    onEnterDir: (String) -> Unit,
    onToggle: (String) -> Unit,
) {
    when {
        searchingNow -> Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator()
        }
        keyword.isEmpty() -> BrowserHintText(
            text = "输入关键字后点搜索\n会递归查找当前目录的子目录（最多 3 层）",
            color = MaterialTheme.colorScheme.outline,
        )
        hits.isEmpty() -> BrowserHintText(
            text = "没有找到匹配的文件\n（仅统计可转换扩展名；最多搜索 3 层 / 800 条）",
            color = MaterialTheme.colorScheme.outline,
        )
        else -> LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(hits, key = { it.path }) { h ->
                if (h.isDir) {
                    BrowserClickableRow(
                        icon = Icons.AutoMirrored.Filled.List,
                        title = h.name,
                        subtitle = h.path,
                        onClick = { onEnterDir(h.path) },
                    )
                } else {
                    val isSelected = selected.contains(h.path)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggle(h.path) }
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.List,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(16.dp))
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(vertical = 4.dp),
                        ) {
                            Text(
                                h.name,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                h.path,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Checkbox(
                            checked = isSelected,
                            onCheckedChange = { onToggle(h.path) },
                        )
                    }
                }
            }
        }
    }
}
