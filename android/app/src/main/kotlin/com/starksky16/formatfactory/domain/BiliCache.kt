package com.starksky16.formatfactory.domain

import java.io.File

/// ============================================================
/// B站（哔哩哔哩）手机客户端「缓存视频」的解析与合并参数。
///
/// 缓存目录结构（Android，实测 tv.danmaku.bili 2023+ 版本）：
///   download/【视频 id】/
///       c_【cid】/                 （老版本是无前缀的 【cid】）
///           entry.json              视频/分P信息（标题、时长、是否下载完成）
///                                   普通投稿读 page_data，番剧/影视读 ep（index_title / index）
///           cover.jpg / danmaku.xml 封面与弹幕（与本功能无关）
///           【qn 清晰度，如 16/80】/
///               index.json          分片索引（本功能不依赖）
///               video.m4s           视频流（DASH，H.264 / HEVC）
///               audio.m4s           音频流（DASH，AAC）
/// 更老的客户端用 FLV 封装：【cid】/0.blv（视频）+ 1.blv（音频）。
///
/// 本文件只做两件事：
///   1. 扫描目录，把「一路视频 + 一路音频」识别成一个可合并的视频
///   2. 给出「无损直接合并」（-c copy）的 FFmpeg 参数
/// 真正的合并由 FfmpegEngine + 任务队列执行，这里不跑 FFmpeg，方便单测。
/// ============================================================
object BiliCache {
    /// 「无损合并」用的预设 id：不在格式清单里，
    /// FfmpegEngine 见到它就只做封装转换（不重新编码）。
    const val COPY_PRESET_ID = "bili_copy"

    /// 双输入（视频 + 音频）无损合并参数。
    /// -map 显式指定，避免某个 m4s 里混入多余轨道时选错流。
    val MERGE_COPY_ARGS: List<String> = listOf(
        "-map", "0:v:0",
        "-map", "1:a:0",
        "-c", "copy",
        "-movflags", "+faststart",
    )

    /// 单输入（只有音频流）时的无损参数。
    val SINGLE_COPY_ARGS: List<String> = listOf(
        "-c", "copy",
        "-movflags", "+faststart",
    )

    /// 常见缓存根目录（B站主客户端 / 国际版）。存在性由调用方判断。
    val COMMON_ROOTS: List<String> = listOf(
        "/storage/emulated/0/Android/data/tv.danmaku.bili/download",
        "/storage/emulated/0/Android/data/com.bilibili.app.in/download",
    )

    /// 扫描缓存目录，返回可合并的视频清单。
    ///
    /// 同一个视频若缓存了多个清晰度，只保留清晰度最高的一条（避免重复条目）。
    fun scan(rootPath: String): List<BiliCacheItem> {
        val root = File(rootPath)
        if (!root.exists() || !root.isDirectory) {
            throw IllegalStateException("目录不存在或无法访问")
        }
        val best = mutableMapOf<String, BiliCacheItem>()
        walk(root, 0, Info(), best)
        return best.values.sortedBy { it.title }
    }

    /// 深度优先扫描：先把目录里出现的 entry.json 合并进上下文，
    /// 一旦发现媒体文件就把「当前目录」当成一个可合并单元，不再向下递归。
    private fun walk(dir: File, depth: Int, info: Info, out: MutableMap<String, BiliCacheItem>) {
        if (depth > 4) return
        val dirName = baseName(dir.path)
        if (dirName.isEmpty() || dirName.startsWith(".")) return

        val entry = readEntry(dir)
        val ctx = if (entry == null) info else info.merge(entry, dir.path)

        val children = try {
            dir.listFiles()
        } catch (_: Exception) {
            null
        } ?: return // 没权限 / 目录已消失：跳过

        val media = mutableListOf<File>()
        val dirs = mutableListOf<File>()
        for (e in children) {
            if (e.isDirectory) {
                dirs.add(e)
            } else if (e.isFile && isMediaFile(baseName(e.path))) {
                media.add(e)
            }
        }

        if (media.isNotEmpty()) {
            val item = buildItem(media, ctx, dir)
            if (item != null) {
                // 同一条视频的多个清晰度目录归到同一个 key，只留清晰度最高的
                val key = "${ctx.entryDir ?: dir.path}|${item.title}"
                val old = out[key]
                if (old == null ||
                    qualityRank(dir.path) > qualityRank(old.sourceDir)
                ) {
                    out[key] = item
                }
            }
            return
        }
        for (d in dirs) {
            walk(d, depth + 1, ctx, out)
        }
    }

    /// 在一个媒体目录里挑出视频流与音频流。
    private fun buildItem(media: List<File>, info: Info, dir: File): BiliCacheItem? {
        var video: File? = null
        var audio: File? = null
        val sorted = media.sortedBy { baseName(it.path) }
        for (f in sorted) {
            val lower = baseName(f.path).lowercase()
            when {
                lower.contains("audio") || isIndexed(lower, 1) -> {
                    if (audio == null) audio = f // 同一路出现多个分片文件时只取第一个
                }
                lower.contains("video") || isIndexed(lower, 0) -> {
                    if (video == null) video = f
                }
                video == null -> {
                    video = f
                }
                else -> {
                    if (audio == null) audio = f
                }
            }
        }

        val input = video ?: audio ?: return null

        val hasVideo = video != null
        val title =
            if (info.displayTitle.isNotEmpty()) info.displayTitle else baseName(dir.path)

        var bytes = 0L
        val files = listOfNotNull(if (hasVideo) input else null, audio)
        for (f in files) {
            try {
                bytes += f.length()
            } catch (_: Exception) {
            }
        }

        return BiliCacheItem(
            title = title,
            videoPath = input.path,
            audioPath = if (hasVideo) audio?.path else null,
            hasVideo = hasVideo,
            qualityTag = info.quality ?: baseName(dir.path),
            sizeBytes = bytes,
            complete = info.completed,
            durationSeconds = info.duration,
            sourceDir = dir.path,
        )
    }

    /// 媒体文件扩展名（B站缓存只会出现这几种）。
    private val mediaExtensions = setOf("m4s", "blv", "flv", "mp4", "m4a", "mp3", "aac")

    private fun isMediaFile(name: String): Boolean {
        val dot = name.lastIndexOf('.')
        if (dot < 0) return false
        return mediaExtensions.contains(name.substring(dot + 1).lowercase())
    }

    /// 老版 B站缓存把视频/音频命名成 0.blv / 1.blv（0 = 视频，1 = 音频）。
    private fun isIndexed(lowerName: String, index: Int): Boolean {
        if (!lowerName.startsWith("$index.")) return false
        val ext = lowerName.substring(2)
        return ext == "blv" || ext == "flv" || ext == "m4s" || ext == "mp4"
    }

    /// 清晰度排序权重：目录名里的数字（如 16 / 32 / 80）越大画质越高。
    private fun qualityRank(dirPath: String): Int = baseName(dirPath).toIntOrNull() ?: -1

    /// 读取目录下的 entry.json（读不到 / 格式异常时返回 null）。
    @Suppress("UNCHECKED_CAST")
    private fun readEntry(dir: File): Map<String, Any?>? {
        val f = File(dir, "entry.json")
        return try {
            if (!f.exists()) {
                null
            } else {
                val json = JsonParser(f.readText()).parse()
                if (json is Map<*, *>) {
                    json as Map<String, Any?>
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun baseName(path: String): String {
        val i = path.lastIndexOf(File.separatorChar)
        return if (i < 0) path else path.substring(i + 1)
    }

    /// 生成安全文件名：去掉文件系统非法字符、压掉换行、截断过长标题。
    fun safeFileName(title: String): String {
        var s = title
            .replace(Regex("""[\\/:*?"<>|\x00-\x1f]"""), "_")
            .replace(Regex("(?U)\\s+"), " ")
            .trim()
        while (s.endsWith(".")) {
            s = s.substring(0, s.length - 1)
        }
        if (s.length > 60) s = s.substring(0, 60).trim()
        return if (s.isEmpty()) "bili_video" else s
    }

    /// 扫描过程中逐层合并的 entry.json 上下文（内层 entry.json 更精确）。
    private data class Info(
        val title: String? = null,
        val part: String? = null,
        val page: Int? = null,
        val quality: String? = null,
        val completed: Boolean = true,
        val duration: Double? = null,
        val entryDir: String? = null,
        val isEp: Boolean = false,
    ) {
        /// 用一份 entry.json 覆盖当前上下文。
        ///
        /// B 站缓存有两种 entry.json 结构，都要认：
        ///  - 普通投稿：`page_data{ part, page, download_title, download_subtitle }`
        ///  - 番剧 / 影视：`ep{ index_title, index }`（没有 page_data，
        ///    只读 page_data 会让番剧缓存拿到空标题、在列表里消失或重名）
        fun merge(json: Map<String, Any?>, dir: String): Info {
            val page = asObject(json["page_data"])
            val ep = asObject(json["ep"])
            val epPart = asText(ep["index_title"])
            val ms = asLong(json["total_time_milli"])
            val isCompleted = json["is_completed"]
            return Info(
                title = asText(json["title"])
                    ?: asText(page["download_title"])
                    ?: this.title,
                part = asText(page["part"])
                    ?: asText(page["download_subtitle"])
                    ?: epPart
                    ?: this.part,
                page = asLong(page["page"])?.toInt()
                    ?: asLong(ep["index"])?.toInt()
                    ?: this.page,
                quality = asText(json["quality_pithy_description"])
                    ?: asText(json["type_tag"])
                    ?: this.quality,
                completed = if (isCompleted is Boolean) isCompleted else this.completed,
                duration = if (ms != null && ms > 0) ms / 1000.0 else this.duration,
                entryDir = dir,
                // 清晰度层的 entry.json 通常没有 ep，靠上下文往下传。
                isEp = epPart != null || this.isEp,
            )
        }

        /// 真正展示的标题：多分P时带上分P名，单P时只用视频标题（避免和分P名重复）。
        ///
        /// 番剧 / 影视例外：每一集都是独立条目，分集标题必须一直带上，
        /// 否则同一部番缓存的多集在列表里会全部重名（且都不带「第 N 话」）。
        val displayTitle: String
            get() {
                val base = (title ?: "").trim()
                val sub = (part ?: "").trim()
                val no = page ?: 1
                var name = if (base.isNotEmpty()) base else sub
                if (sub.isNotEmpty() && sub != name) {
                    if (isEp) {
                        // ep.index_title 本身一般已含「第 N 话」，不再补 P 号，避免「第1话 … - P1」这种怪名
                        name = "$name - $sub"
                    } else if (no > 1) {
                        name = "$name - P$no $sub"
                    }
                }
                return name.trim()
            }
    }

}

@Suppress("UNCHECKED_CAST")
private fun asObject(v: Any?): Map<String, Any?> {
    if (v !is Map<*, *>) return emptyMap()
    return v as Map<String, Any?>
}

private fun asText(v: Any?): String? {
    if (v == null) return null
    val s = v.toString().trim()
    return if (s.isEmpty()) null else s
}

private fun asLong(v: Any?): Long? {
    if (v is Byte || v is Short || v is Int || v is Long) return (v as Number).toLong()
    if (v is Number) return v.toLong()
    return v?.toString()?.trim()?.toLongOrNull()
}

/// 一条「可合并的缓存视频」。
data class BiliCacheItem(
    /// 展示 / 输出用标题（未做文件名清洗，落盘前用 [BiliCache.safeFileName]）。
    val title: String,
    /// 主输入：有视频流时是视频文件，只有音频时是音频文件。
    val videoPath: String,
    /// 独立音频流；null 表示源里没有单独音轨（或本来就是纯音频缓存）。
    val audioPath: String?,
    /// 是否含视频流（false = 纯音频缓存）。
    val hasVideo: Boolean,
    /// 清晰度展示名，如 "360P"；读不到时用清晰度目录名。
    val qualityTag: String,
    /// 视频流 + 音频流的总字节数。
    val sizeBytes: Long,
    /// entry.json 的 is_completed；false 表示这集可能没下载完。
    val complete: Boolean,
    /// entry.json 的 total_time_milli 换算的时长（秒）；读不到为 null。
    val durationSeconds: Double?,
    /// 该条目所在目录（列表去重用）。
    val sourceDir: String,
)

/// 轻量 JSON 解析器（仅支持 JSON 值：对象 / 数组 / 字符串 / 数字 / 布尔 / null）。
///
/// 不依赖 Android 的 org.json，以便 BiliCache 在纯 JVM 单测中直接运行。
private class JsonParser(private val text: String) {
    private var pos = 0

    fun parse(): Any? {
        skipWs()
        val value = parseValue()
        skipWs()
        if (pos != text.length) throw IllegalArgumentException("JSON 尾部有多余内容")
        return value
    }

    private fun skipWs() {
        while (pos < text.length && text[pos].isWhitespace()) pos++
    }

    private fun parseValue(): Any? {
        if (pos >= text.length) throw IllegalArgumentException("JSON 意外结束")
        return when (val c = text[pos]) {
            '{' -> parseObject()
            '[' -> parseArray()
            '"' -> parseString()
            't' -> parseLiteral("true", true)
            'f' -> parseLiteral("false", false)
            'n' -> parseLiteral("null", null)
            else -> if (c == '-' || c in '0'..'9') {
                parseNumber()
            } else {
                throw IllegalArgumentException("JSON 非法字符 '$c'")
            }
        }
    }

    private fun parseLiteral(literal: String, value: Any?): Any? {
        if (!text.startsWith(literal, pos)) throw IllegalArgumentException("JSON 非法字面量")
        pos += literal.length
        return value
    }

    private fun parseObject(): Map<String, Any?> {
        pos++ // {
        val map = LinkedHashMap<String, Any?>()
        skipWs()
        if (pos < text.length && text[pos] == '}') {
            pos++
            return map
        }
        while (true) {
            skipWs()
            if (pos >= text.length || text[pos] != '"') {
                throw IllegalArgumentException("JSON 对象键必须是字符串")
            }
            val key = parseString()
            skipWs()
            if (pos >= text.length || text[pos] != ':') {
                throw IllegalArgumentException("JSON 对象缺少冒号")
            }
            pos++
            skipWs()
            map[key] = parseValue()
            skipWs()
            if (pos >= text.length) throw IllegalArgumentException("JSON 对象未闭合")
            if (text[pos] == ',') {
                pos++
            } else if (text[pos] == '}') {
                pos++
                return map
            } else {
                throw IllegalArgumentException("JSON 对象缺少逗号或右括号")
            }
        }
    }

    private fun parseArray(): List<Any?> {
        pos++ // [
        val list = mutableListOf<Any?>()
        skipWs()
        if (pos < text.length && text[pos] == ']') {
            pos++
            return list
        }
        while (true) {
            skipWs()
            list.add(parseValue())
            skipWs()
            if (pos >= text.length) throw IllegalArgumentException("JSON 数组未闭合")
            if (text[pos] == ',') {
                pos++
            } else if (text[pos] == ']') {
                pos++
                return list
            } else {
                throw IllegalArgumentException("JSON 数组缺少逗号或右括号")
            }
        }
    }

    private fun parseString(): String {
        pos++ // 开引号
        val sb = StringBuilder()
        while (pos < text.length) {
            val c = text[pos++]
            when (c) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (pos >= text.length) throw IllegalArgumentException("JSON 转义未结束")
                    when (val e = text[pos++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 > text.length) throw IllegalArgumentException("JSON \\u 转义不完整")
                            val hex = text.substring(pos, pos + 4)
                            pos += 4
                            val code = hex.toIntOrNull(16)
                                ?: throw IllegalArgumentException("JSON \\u 转义非法")
                            sb.append(code.toChar())
                        }
                        else -> throw IllegalArgumentException("JSON 非法转义 '$e'")
                    }
                }
                else -> sb.append(c)
            }
        }
        throw IllegalArgumentException("JSON 字符串未闭合")
    }

    private fun parseNumber(): Any {
        val start = pos
        if (pos < text.length && text[pos] == '-') pos++
        if (pos >= text.length || text[pos] !in '0'..'9') {
            throw IllegalArgumentException("JSON 数字非法")
        }
        if (text[pos] == '0') {
            pos++
        } else {
            while (pos < text.length && text[pos] in '0'..'9') pos++
        }
        var isInt = true
        if (pos < text.length && text[pos] == '.') {
            isInt = false
            pos++
            if (pos >= text.length || text[pos] !in '0'..'9') {
                throw IllegalArgumentException("JSON 小数非法")
            }
            while (pos < text.length && text[pos] in '0'..'9') pos++
        }
        if (pos < text.length && (text[pos] == 'e' || text[pos] == 'E')) {
            isInt = false
            pos++
            if (pos < text.length && (text[pos] == '+' || text[pos] == '-')) pos++
            if (pos >= text.length || text[pos] !in '0'..'9') {
                throw IllegalArgumentException("JSON 指数非法")
            }
            while (pos < text.length && text[pos] in '0'..'9') pos++
        }
        val raw = text.substring(start, pos)
        return if (isInt) raw.toLongOrNull() ?: raw.toDouble() else raw.toDouble()
    }
}
