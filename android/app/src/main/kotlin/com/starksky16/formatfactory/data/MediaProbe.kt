package com.starksky16.formatfactory.data

import com.antonkarpenko.ffmpegkit.FFprobeKit
import com.starksky16.formatfactory.domain.MediaInfo
import org.json.JSONObject

/// 用 FFprobe 读取媒体文件的基本信息（时长、分辨率、编码等）。
/// 原 Dart MediaProbe 的 Kotlin 版本：直接同步调用 FFprobeKit（调用方放到 IO 线程）。
object MediaProbe {

    /// 读取失败（文件损坏/无法识别）时返回 null，由 UI 提示用户。
    fun probe(path: String): MediaInfo? {
        return try {
            val session = FFprobeKit.getMediaInformation(path)
            val info = session.mediaInformation ?: return null

            var hasVideo = false
            var hasAudio = false
            var hasAttachedPic = false
            var videoCodec: String? = null
            var audioCodec: String? = null
            var width: Int? = null
            var height: Int? = null
            // FFprobe 返回的是字符串，转成数字方便展示
            val bitrate = info.bitrate?.toIntOrNull()
            val duration = info.duration?.toDoubleOrNull() ?: 0.0

            for (stream in info.streams.orEmpty()) {
                val type = stream.type ?: ""
                if (type == "video") {
                    hasVideo = true
                    if (videoCodec == null) videoCodec = stream.codec
                    if (width == null) {
                        val w = stream.width
                        if (w != null && w > 0) width = w.toInt()
                    }
                    if (height == null) {
                        val h = stream.height
                        if (h != null && h > 0) height = h.toInt()
                    }
                    // disposition.attached_pic == 1 → 该流是内嵌封面而非真实画面。
                    // FFmpegKit 里 disposition 可能是 org.json.JSONObject，也可能是
                    // 已解析成 Map 的对象；两种都兼容，最后再用字符串兜底。
                    val disposition: Any? = stream.getProperty("disposition")
                    val attached = when {
                        disposition is JSONObject -> disposition.optInt("attached_pic", 0) == 1 ||
                            disposition.optString("attached_pic", "") == "1"

                        disposition is Map<*, *> -> disposition["attached_pic"]?.toString() == "1"

                        disposition != null -> {
                            val text = disposition.toString()
                            text.contains("\"attached_pic\":1") ||
                                text.contains("\"attached_pic\": 1")
                        }

                        else -> false
                    }
                    if (attached) hasAttachedPic = true
                } else if (type == "audio") {
                    hasAudio = true
                    if (audioCodec == null) audioCodec = stream.codec
                }
            }

            MediaInfo(
                durationSeconds = duration,
                hasVideo = hasVideo,
                hasAudio = hasAudio,
                videoCodec = videoCodec,
                audioCodec = audioCodec,
                width = width,
                height = height,
                bitrate = bitrate,
                fileBytes = 0, // 由调用方结合 File 补齐展示（避免同步 IO）
                hasAttachedPic = hasAttachedPic,
            )
        } catch (_: Throwable) {
            null
        }
    }
}
