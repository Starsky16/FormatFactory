package com.starksky16.formatfactory.domain

import java.util.Locale
import kotlin.math.roundToInt

/// 领域模型：媒体类别、转换设置、转换任务。全部纯数据对象，便于测试。

/// 三大媒体类别：对应首页“视频 / 音频 / 图片”三个入口。
enum class MediaKind(val label: String, val dirName: String) {
    VIDEO("视频", "video"),
    AUDIO("音频", "audio"),
    IMAGE("图片", "image"),
}

/// 转换设置里可调的参数项（每种目标格式声明自己需要展示哪些项）。
/// [jsonKey] 沿用历史库 settings_json 的字段名（与旧 Dart 版 e.name 一致），保证旧记录可读。
enum class SettingKey(val jsonKey: String) {
    RESOLUTION("resolution"),
    VIDEO_QUALITY("videoQuality"),
    VIDEO_BITRATE("videoBitrate"),
    FRAME_RATE("frameRate"),
    VIDEO_ENCODER("videoEncoder"),
    AUDIO_ENCODER("audioEncoder"),
    CONTAINER("container"),
    AUDIO_BITRATE("audioBitrate"),
    SAMPLE_RATE("sampleRate"),
    CHANNELS("channels"),
    IMAGE_QUALITY("imageQuality"),
    TRIM_START("trimStart"),
    TRIM_END("trimEnd"),
    SEGMENT_MINUTES("segmentMinutes"),
    TARGET_VOLUME_MB("targetVolumeMB"),
    RESOLUTION_CAP("resolutionCap"),
    FPS_CAP("fpsCap");

    companion object {
        private val byJsonKey = entries.associateBy { it.jsonKey }

        fun fromJsonKey(key: String): SettingKey? = byJsonKey[key]
    }
}

/// 一次转换的全部用户设置：key -> 选中的选项文本。
data class ConvertSettings(val values: Map<SettingKey, String> = emptyMap()) {
    fun of(key: SettingKey): String = values[key] ?: ""

    /// 简洁展示已选的关键参数（用于任务列表小字说明）。数值型字段留空表示“自动”，展示时跳过。
    val summary: String
        get() {
            val nonEmpty = values.values.filter { it.trim().isNotEmpty() }
            if (nonEmpty.isEmpty()) return "默认参数"
            return nonEmpty.joinToString(" · ")
        }

    companion object {
        val empty = ConvertSettings()
    }
}

/// 单个转换任务的状态。
enum class TaskStatus(val label: String) {
    QUEUED("排队中"),
    RUNNING("转换中"),
    SUCCEEDED("完成"),
    FAILED("失败"),
    CANCELED("已取消");

    val isFinished: Boolean
        get() = this == SUCCEEDED || this == FAILED || this == CANCELED
}

/// 一次转换任务（加入队列后按设置里的并行数执行）。
data class ConvertTask(
    val id: String,
    val kind: MediaKind,
    val inputPath: String,
    val inputName: String,
    val presetId: String,
    val presetName: String,
    val settings: ConvertSettings,
    val outputPath: String,
    val createdAt: Long,
    /// 非空 = “脱壳”任务（如 ncm），不走 FFmpeg 而是调用原生解密实现。
    val unlockFormat: String? = null,
    /// 脱壳任务的输出目录；成功后 outputPath 被改写成真实产物文件，重试靠本字段还原。
    val unlockDestDir: String? = null,
    /// 非空 = 把两路流合成一个文件（B站缓存 video.m4s + audio.m4s），值为第二路（音频流）路径。
    val mergeAudioPath: String? = null,
    val safTreeUri: String? = null,
    val mediaStoreDir: String? = null,
    val inputDurationSeconds: Double? = null,
    val inputBytes: Int? = null,
    val inputHasAttachedPic: Boolean = false,
    val status: TaskStatus = TaskStatus.QUEUED,
    val progress: Double = 0.0,
    val error: String? = null,
) {
    /// 产物是否需要“搬运”到用户可见位置（SAF 目录 / 系统下载目录）。
    val needsExport: Boolean
        get() = safTreeUri != null || mediaStoreDir != null
}

/// FFprobe 读出的媒体基本信息（展示在文件列表里）。
data class MediaInfo(
    val durationSeconds: Double,
    val hasVideo: Boolean = false,
    val hasAudio: Boolean = false,
    val videoCodec: String? = null,
    val audioCodec: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val bitrate: Int? = null,
    val fileBytes: Int = 0,
    /// 第一个视频流是否为内嵌封面（attached_pic，常见于带封面的音乐文件）。
    val hasAttachedPic: Boolean = false,
) {
    val resolutionText: String
        get() = when {
            width != null && height != null -> "$width×$height"
            width != null -> "$width 宽"
            else -> "未知分辨率"
        }

    val durationText: String
        get() = if (durationSeconds > 0) formatClock(durationSeconds) else "--:--"

    /// "12:34 · 1920×1080 · h264" 这样的一行摘要。
    val line: String
        get() = when {
            hasVideo -> "$durationText · $resolutionText · $videoCodec"
            hasAudio -> "$durationText · ${audioCodec ?: "未知编码"}"
            else -> resolutionText
        }
}

/// 一条转码历史（由任务数据落库后还原）。
data class HistoryEntry(
    val taskId: String,
    val kind: MediaKind,
    val inputName: String,
    val inputPath: String,
    val presetId: String,
    val presetName: String,
    val settings: ConvertSettings,
    val outputPath: String,
    val status: TaskStatus,
    val createdAt: Long,
    val finishedAt: Long,
    val inputBytes: Int? = null,
)

/// 秒 -> "1:23:45" / "12:34"。
fun formatClock(seconds: Double): String {
    val total = seconds.roundToInt()
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    val ss = s.toString().padStart(2, '0')
    if (h > 0) return "$h:${m.toString().padStart(2, '0')}:$ss"
    return "$m:$ss"
}

/// 文件大小 -> "2.3 MB"。
fun formatBytes(bytes: Int): String {
    if (bytes <= 0) return ""
    val units = listOf("B", "KB", "MB", "GB")
    var v = bytes.toDouble()
    var i = 0
    while (v >= 1024 && i < units.size - 1) {
        v /= 1024
        i++
    }
    val text = if (v >= 100) String.format(Locale.US, "%.0f", v) else String.format(Locale.US, "%.1f", v)
    return "$text ${units[i]}"
}
