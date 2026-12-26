package com.starksky16.formatfactory.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.starksky16.formatfactory.domain.MediaKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/// 应用设置（原 Dart AppSettings）。
///
/// 输出目标（见 [targetOf]，所有媒体类别共用）：
///  - [TARGET_DEFAULT] = 手机 `Download/FormatExport/<类别>/`（默认，文件管理器可见）
///  - [TARGET_APP]     = 应用专属目录（免权限，卸载即删）
///  - 一段 `content://…` SAF 目录 uri，或"内建文件浏览器"选中的绝对路径
/// [pickerMode]：'saf' = 系统文件选择器（默认）；'manage' = 文件管理权限 + 自建浏览器。
/// [dirPickerMode]：选择"自定义输出目录"时用哪种方式，取值同为 'saf' / 'manage'。
data class AppSettings(
    val pickerMode: String = "saf",
    val outputTarget: String = "default",
    val dirPickerMode: String = "saf",
    val notificationsEnabled: Boolean = true,
    val concurrentTasks: Int = 1,
) {
    /// 默认输出目录：手机 `Download/FormatExport/<类别>/`。
    /// 有存储权限时直接写入；没有时由 MediaStore 导入（见 FileStore / StorageRepository）。
    ///
    /// 输出目标按类别仍落在各自子目录（`<目标>/<类别>/`），
    /// 这里只是返回统一的目标值。
    fun targetOf(kind: MediaKind): String = outputTarget

    companion object {
        /// 默认输出目录：手机 `Download/FormatExport/<类别>/`。
        const val TARGET_DEFAULT = "default"

        /// 应用专属目录：`Android/data/<包名>/files/FormatFactory/<类别>/`。
        const val TARGET_APP = "app"
    }
}

/// 纯逻辑：按旧版三类输出设置做一次性迁移。
/// 旧版三类设置完全一致 → 沿用；否则（含从未设置）→ 回落默认目录；
/// 已写入统一的新键 `out.target` 时优先用新键（原 Dart build() 的判定顺序）。
fun resolveLegacyOutputTarget(
    video: String?,
    audio: String?,
    image: String?,
    currentTarget: String?,
): String {
    val legacy = if (video != null && video == audio && audio == image) video else null
    return currentTarget ?: legacy ?: AppSettings.TARGET_DEFAULT
}

/// 从旧 Flutter 版 SharedPreferences 一次性迁移设置。
///
/// 旧版 `shared_preferences` 插件在 Android 上写入独立的 `FlutterSharedPreferences`
/// 文件，且所有 key 带 `flutter.` 前缀。这里按 key 逐个拷贝（新文件里已有的 key 不覆盖，
/// 保证迁移只生效一次、之后用户改的新值不会被旧值顶回去）。
///
/// 返回实际迁移的 key 数量（纯逻辑，便于单测用 Map 注入）。
fun migrateFlutterSettings(
    old: Map<String, Any?>,
    currentHas: (String) -> Boolean,
    putString: (String, String) -> Unit,
    putBoolean: (String, Boolean) -> Unit,
    putInt: (String, Int) -> Unit,
): Int {
    var count = 0
    fun string(key: String) {
        val v = old["flutter.$key"] as? String ?: return
        if (!currentHas(key)) {
            putString(key, v)
            count++
        }
    }
    fun bool(key: String) {
        val v = old["flutter.$key"] as? Boolean ?: return
        if (!currentHas(key)) {
            putBoolean(key, v)
            count++
        }
    }
    fun int(key: String) {
        val v = old["flutter.$key"]
        val n = when (v) {
            is Number -> v.toInt()
            is String -> v.toIntOrNull()
            else -> null
        } ?: return
        if (!currentHas(key)) {
            putInt(key, n)
            count++
        }
    }
    string("picker.mode")
    string("out.picker")
    string("out.target")
    // 旧版三类输出设置的兼容键，交给 resolveLegacyOutputTarget 判定
    string("out.video")
    string("out.audio")
    string("out.image")
    bool("notify.enabled")
    int("queue.concurrent")
    return count
}

/// 应用设置持久化（SharedPreferences + StateFlow，原 Dart AppSettingsNotifier）。
class AppPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    init {
        migrateFromFlutter(context)
    }

    private val _settings = MutableStateFlow(readSettings())

    /// 当前设置（Compose 侧 collectAsState / 任务队列读 .value）。
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private fun readSettings(): AppSettings = AppSettings(
        pickerMode = prefs.getString(KEY_PICKER, null) ?: "saf",
        outputTarget = resolveLegacyOutputTarget(
            video = prefs.getString(KEY_OUT_VIDEO, null),
            audio = prefs.getString(KEY_OUT_AUDIO, null),
            image = prefs.getString(KEY_OUT_IMAGE, null),
            currentTarget = prefs.getString(KEY_OUT_TARGET, null),
        ),
        dirPickerMode = prefs.getString(KEY_DIR_PICKER, null) ?: "saf",
        notificationsEnabled = prefs.getBoolean(KEY_NOTIFY, true),
        concurrentTasks = prefs.getInt(KEY_CONCURRENT, 1),
    )

    /// 把旧 Flutter 版设置迁到新文件（一次性；失败不影响启动）。
    private fun migrateFromFlutter(context: Context) {
        try {
            val old = context.getSharedPreferences(FLUTTER_PREFS_NAME, Context.MODE_PRIVATE).all
            if (old.isEmpty()) return
            val editor = prefs.edit()
            var changed = 0
            migrateFlutterSettings(
                old = old,
                currentHas = { prefs.contains(it) },
                putString = { k, v -> editor.putString(k, v); changed++ },
                putBoolean = { k, v -> editor.putBoolean(k, v); changed++ },
                putInt = { k, v -> editor.putInt(k, v); changed++ },
            )
            if (changed > 0) editor.apply()
        } catch (_: Exception) {
            // 迁移失败不阻塞启动，用默认值即可
        }
    }

    /// 切换读取文件方式：'saf' / 'manage'。
    fun setPickerMode(mode: String) {
        _settings.value = _settings.value.copy(pickerMode = mode)
        persist()
    }

    /// 切换"自定义输出目录"的选择方式：'saf' / 'manage'。
    fun setDirPickerMode(mode: String) {
        _settings.value = _settings.value.copy(dirPickerMode = mode)
        persist()
    }

    /// 设置输出目标（所有媒体类别共用）
    /// （[AppSettings.TARGET_DEFAULT] / [AppSettings.TARGET_APP] / SAF uri / 绝对路径）。
    fun setOutput(target: String) {
        _settings.value = _settings.value.copy(outputTarget = target)
        persist()
    }

    /// 通知（后台进度条）开关。
    fun setNotificationsEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(notificationsEnabled = enabled)
        persist()
    }

    /// 设置并行任务数（1~8）。
    fun setConcurrentTasks(n: Int) {
        _settings.value = _settings.value.copy(concurrentTasks = n.coerceIn(1, 8))
        persist()
    }

    /// 与 Dart 的 _persist() 对齐：每次改动写回全部五个键。
    private fun persist() {
        val s = _settings.value
        prefs.edit {
            putString(KEY_PICKER, s.pickerMode)
            putString(KEY_DIR_PICKER, s.dirPickerMode)
            putString(KEY_OUT_TARGET, s.outputTarget)
            putBoolean(KEY_NOTIFY, s.notificationsEnabled)
            putInt(KEY_CONCURRENT, s.concurrentTasks)
        }
    }

    companion object {
        private const val PREFS_NAME = "formatfactory_settings"
        private const val FLUTTER_PREFS_NAME = "FlutterSharedPreferences"

        private const val KEY_PICKER = "picker.mode"
        private const val KEY_DIR_PICKER = "out.picker"
        private const val KEY_OUT_TARGET = "out.target"

        // 旧版按类别分设的三个键，仅用于一次性迁移读取
        private const val KEY_OUT_VIDEO = "out.video"
        private const val KEY_OUT_AUDIO = "out.audio"
        private const val KEY_OUT_IMAGE = "out.image"

        private const val KEY_NOTIFY = "notify.enabled"
        private const val KEY_CONCURRENT = "queue.concurrent"
    }
}
