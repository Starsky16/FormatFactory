package com.starksky16.formatfactory.domain

import com.antonkarpenko.ffmpegkit.FFmpegKit
import com.antonkarpenko.ffmpegkit.FFmpegKitConfig
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToLong

/// FFmpeg 执行引擎：负责把"任务"翻译成一条 FFmpeg 命令，
/// 并校验底层 FFmpeg 二进制是否就绪。
///
/// 真正"跑起来"的动作在 TaskQueue 里做（串行队列调度），
/// 这里只负责命令拼装和就绪检查，保持单一职责、好读好测。
object FfmpegEngine {
    /// 压缩任务的虚拟 presetId：不是真的格式预设，命令走两遍编码专用构建。
    const val COMPRESS_PRESET_ID = "video_compress"

    private var ready = false

    /// 硬编探测结果缓存（首次进压缩页/任务时探测一次）。
    private var hwEncoderOk: Boolean? = null

    /// 支持内嵌封面（attached_pic）的音频容器。WAV 放不下封面；
    /// ogg/opus 理论上支持但各 FFmpeg 版本行为不一，保守不放开。
    private val coverableExts = setOf("mp3", "m4a", "flac")

    /// 两遍编码的 passlog 统计文件路径（pass1 写、pass2 读、完成后由队列删除）。
    fun passlogPath(task: ConvertTask): String = "${task.outputPath}.passlog"

    /// 校验 FFmpeg 二进制可用（首次会加载原生库，约 1 秒）。
    fun ensureReady(): Boolean {
        if (ready) return true
        try {
            val version = FFmpegKitConfig.getFFmpegVersion()
            ready = !version.isNullOrEmpty()
        } catch (_: Throwable) {
            ready = false
        }
        return ready
    }

    /// 设备是否支持 MediaCodec H.264 硬件编码（探测一次后缓存）。
    /// 不支持则压缩自动走软编两遍。
    /// 插件没有查询编码器的 API，跑一次 `-encoders` 从日志解析。
    fun hwEncoderAvailable(): Boolean {
        hwEncoderOk?.let { return it }
        var ok = false
        try {
            val session = FFmpegKit.execute("-hide_banner -encoders")
            val logs = session.getAllLogsAsString() ?: ""
            ok = logs.contains("h264_mediacodec")
        } catch (_: Throwable) {
            ok = false
        }
        hwEncoderOk = ok
        return ok
    }

    /// 压缩命令共用的码率与上限参数（软编/硬编两路共用）。
    ///
    /// 目标体积过小时抛 [IllegalArgumentException]（调用方应报错）。
    /// 格式：[caps, 码率三件套]。
    private fun compressRateArgs(task: ConvertTask): List<String> {
        val s = task.settings
        val targetMB = s.of(SettingKey.TARGET_VOLUME_MB).trim().toIntOrNull() ?: 0
        val dur = effectiveDuration(
            sourceDuration = task.inputDurationSeconds ?: 0.0,
            trimStart = s.of(SettingKey.TRIM_START),
            trimEnd = s.of(SettingKey.TRIM_END),
        )
        val rates = calcBitrates(
            targetBytes = targetMB * 1024 * 1024,
            durationSeconds = dur,
        ) ?: throw IllegalArgumentException("目标体积相对时长太小，无法计算视频码率")

        val args = mutableListOf<String>()
        // 分辨率/帧率上限（留空 = 不限制）。
        // filter 表达式里的逗号必须转义（\,），否则被 filtergraph 当成
        // filter 链分隔符劈开（实测报 No such filter: '1080)'）
        val capMatch = Regex("""(\d+)""").find(s.of(SettingKey.RESOLUTION_CAP).trim())
        if (capMatch != null) {
            // 高度取 min(ih, N)：不超过上限，也不放大低分辨率源
            args.addAll(listOf("-vf", "\"scale=-2:min(ih\\,${capMatch.groupValues[1]})\""))
        }
        val fps = s.of(SettingKey.FPS_CAP).trim().toIntOrNull()
        if (fps != null && fps > 0) args.addAll(listOf("-r", "$fps"))

        val maxrate = roundDart(rates.videoKbps * 1.5)
        args.addAll(
            listOf(
                "-b:v", "${rates.videoKbps}k",
                "-maxrate", "${maxrate}k",
                "-bufsize", "${maxrate}k", // 1.5× 码率的缓冲，平滑码率波动
            )
        )
        return args
    }

    /// 把任务拼成一条 FFmpeg 命令行字符串。
    ///
    /// 底层引擎支持用引号包裹含空格的路径，这里统一给路径加引号。
    /// 结构：-y [-ss 开始] -i 输入 [第二路输入] [-t 时长] [编码参数...] 输出
    ///  - 普通任务：[inputPath] 一路输入，编码参数来自所选格式预设
    ///  - B站缓存合并（presetId = bili_copy）：两路输入 + "-c copy" 直接封装，不重新编码
    ///  - 压缩任务（presetId = video_compress）：路由到两遍编码命令（pass2）
    ///  - 填了裁剪（trimStart/trimEnd）：`-ss` 注入在 `-i` 之前（输入级 seek），
    ///    `-t` 为裁剪后有效时长；remux+裁剪 = 关键帧粗切
    fun buildCommand(task: ConvertTask): String {
        if (task.presetId == COMPRESS_PRESET_ID) {
            return buildCompressCommand(task, pass = 2)
        }
        val preset = presetById(task.kind, task.presetId)
        val secondary = task.mergeAudioPath
        var args: List<String> = preset?.buildArgs?.invoke(task.settings)
            ?: if (task.presetId == BiliCache.COPY_PRESET_ID) {
                if (secondary != null) BiliCache.MERGE_COPY_ARGS else BiliCache.SINGLE_COPY_ARGS
            } else {
                emptyList()
            }

        // JPG 直通：源与目标同为 JPG 且用户没改尺寸/画质时，流复制保住 EXIF
        //（FFmpeg 重编码图片必丢 EXIF，这是唯一可靠的保留路径）
        if (isJpgPassthrough(task)) args = listOf("-c:v", "copy")

        // 封面保留：源音频带内嵌封面且目标容器装得下时，
        // 显式映射音轨与封面流（封面不重编码），否则默认流选择/-vn 会把封面丢掉
        if (task.kind == MediaKind.AUDIO &&
            task.inputHasAttachedPic &&
            coverableExts.contains(extensionOf(task.outputPath))
        ) {
            args = args.filter { it != "-vn" } + listOf(
                "-map", "0:a:0",
                "-map", "0:v:0",
                "-c:v", "copy",
                "-disposition:v:0", "attached_pic",
            )
        }

        val trim = trimInjection(task)
        val out = mutableListOf<String>()
        out.add("-hide_banner")
        out.add("-y") // 允许覆盖同名输出
        trim?.inputArgs?.let { out.addAll(it) }
        out.addAll(listOf("-i", quote(task.inputPath)))
        if (secondary != null) out.addAll(listOf("-i", quote(secondary)))
        trim?.outputArgs?.let { out.addAll(it) }
        out.addAll(args)
        out.addAll(listOf("-map_metadata", "0")) // 显式保留源文件的容器级标签（默认行为，防引擎差异）
        out.add(quote(task.outputPath))
        return out.joinToString(" ")
    }

    /// 压缩任务的两遍编码命令（presetId = video_compress，软编兜底）。
    ///
    ///   pass 1：分析遍（`-an -f null /dev/null`），生成 passlog 统计文件
    ///   pass 2：按 pass1 的统计精确分配码率，编码正片
    ///
    /// 码率按"目标体积 × 裁剪后时长"反推（[calcBitrates]）；目标体积过小
    /// 抛 [IllegalArgumentException]——入队前应由 UI 校验，不出垃圾文件。
    fun buildCompressCommand(task: ConvertTask, pass: Int): String {
        val audioKbps = compressAudioKbps(task)
        val videoArgs = mutableListOf<String>()
        videoArgs.addAll(compressRateArgs(task))
        videoArgs.addAll(
            listOf(
                "-c:v", "libx264",
                "-preset", "veryfast", // 两遍编码耗时敏感，veryfast 平衡速度与压缩率
                "-pass", "$pass",
                "-passlogfile", quote(passlogPath(task)),
            )
        )

        val trim = trimInjection(task)
        val out = mutableListOf<String>()
        out.add("-hide_banner")
        out.add("-y")
        trim?.inputArgs?.let { out.addAll(it) }
        out.addAll(listOf("-i", quote(task.inputPath)))
        trim?.outputArgs?.let { out.addAll(it) }
        out.addAll(videoArgs)
        if (pass == 1) {
            out.addAll(
                listOf(
                    "-an", // 分析遍不碰音频
                    "-f", "null",
                    "\"/dev/null\"",
                )
            )
        } else {
            out.addAll(
                listOf(
                    "-pix_fmt", "yuv420p", // 全设备兼容的像素格式
                    "-c:a", "aac",
                    "-b:a", "${audioKbps}k",
                    "-map_metadata", "0",
                    "-movflags", "+faststart", // 压完可直接发微信/边下边播
                    quote(task.outputPath),
                )
            )
        }
        return out.joinToString(" ")
    }

    /// 压缩任务的硬件加速命令：MediaCodec H.264 单遍编码。
    ///
    /// 快 5~10 倍，但 MediaCodec 不支持两遍编码（无 -pass/-passlogfile/-preset），
    /// 体积命中精度略降（±15~20%）。设备不支持或执行失败时由队列自动回退
    /// [buildCompressCommand] 软编两遍。
    fun buildHardwareCompressCommand(task: ConvertTask): String {
        val audioKbps = compressAudioKbps(task)
        val trim = trimInjection(task)
        val out = mutableListOf<String>()
        out.addAll(listOf("-hide_banner", "-y"))
        trim?.inputArgs?.let { out.addAll(it) }
        out.addAll(listOf("-i", quote(task.inputPath)))
        trim?.outputArgs?.let { out.addAll(it) }
        out.addAll(compressRateArgs(task))
        out.addAll(
            listOf(
                "-c:v", "h264_mediacodec",
                "-pix_fmt", "nv12", // MediaCodec 编码器偏好的输入像素格式
                "-c:a", "aac",
                "-b:a", "${audioKbps}k",
                "-map_metadata", "0",
                "-movflags", "+faststart",
                quote(task.outputPath),
            )
        )
        return out.joinToString(" ")
    }

    /// 压缩音频码率：与 [calcBitrates] 同一套降档逻辑（视频码率不足 300k → 64k）。
    private fun compressAudioKbps(task: ConvertTask): Int {
        val s = task.settings
        val targetMB = s.of(SettingKey.TARGET_VOLUME_MB).trim().toIntOrNull() ?: 0
        val dur = effectiveDuration(
            sourceDuration = task.inputDurationSeconds ?: 0.0,
            trimStart = s.of(SettingKey.TRIM_START),
            trimEnd = s.of(SettingKey.TRIM_END),
        )
        return calcBitrates(
            targetBytes = targetMB * 1024 * 1024,
            durationSeconds = dur,
        )?.audioKbps ?: 128
    }

    /// 裁剪注入：解析 trimStart/trimEnd，返回要插进命令的参数。
    /// 返回 null = 没有有效裁剪（未填/非法/倒序/覆盖全程），不加任何参数。
    ///   - inputArgs：`-ss 开始`，必须位于 `-i` 之前（输入级 seek）
    ///   - outputArgs：`-t 有效时长`（输出侧限制）
    private data class TrimInjection(
        val inputArgs: List<String>,
        val outputArgs: List<String>,
    )

    private fun trimInjection(task: ConvertTask): TrimInjection? {
        val start = parseClockInput(task.settings.of(SettingKey.TRIM_START))
        val end = parseClockInput(task.settings.of(SettingKey.TRIM_END))
        if (start == null && end == null) return null

        val src = task.inputDurationSeconds ?: 0.0
        if (src > 0) {
            // 与 effectiveDuration 同一套夹取规则：倒序/整体越界 = 无效
            val s = (start ?: 0.0).coerceIn(0.0, src)
            val e = (end ?: src).coerceIn(s, src)
            val dur = e - s
            // 无效裁剪，或夹取后覆盖全程（不需要裁）→ 都不注入
            if (dur <= 0 || dur >= src) return null
            return TrimInjection(
                inputArgs = if (s > 0) listOf("-ss", num(s)) else emptyList(),
                outputArgs = listOf("-t", num(dur)),
            )
        }

        // 没读到源时长时的兜底：结束时刻当作"从头切到该时刻"的时长
        val inputArgs =
            if (start != null && start > 0) listOf("-ss", num(start)) else emptyList()
        var dur: Double? = null
        if (start != null && end != null) {
            val d = end - start
            dur = if (d > 0) d else null
        } else if (end != null) {
            dur = end
        }
        val outputArgs = dur?.let { listOf("-t", num(it)) } ?: emptyList()
        if (inputArgs.isEmpty() && outputArgs.isEmpty()) return null
        return TrimInjection(inputArgs = inputArgs, outputArgs = outputArgs)
    }

    /// 秒数 -> 命令参数文本：整数不带小数点，小数保留 2 位。
    private fun num(v: Double): String {
        if (v == Math.round(v).toDouble()) return v.roundToLong().toString()
        return String.format(Locale.US, "%.2f", v)
    }

    /// JPG 直通判定：图片任务、源与目标同为 JPG、未改尺寸、画质为默认。
    /// 任一条件不满足都走正常重编码（EXIF 会丢，属已知取舍）。
    fun isJpgPassthrough(task: ConvertTask): Boolean {
        if (task.kind != MediaKind.IMAGE) return false
        if (extensionOf(task.inputPath) != "jpg" ||
            extensionOf(task.outputPath) != "jpg"
        ) {
            return false
        }
        return task.settings.of(SettingKey.RESOLUTION) == "原始尺寸" &&
            imageQualityOf(task.settings) == 80
    }

    /// 取路径/文件名的扩展名（小写；无点返回空串）。
    private fun extensionOf(path: String): String {
        val dot = path.lastIndexOf('.')
        val slash = path.lastIndexOf('/')
        if (dot < 0 || dot < slash) return ""
        return path.substring(dot + 1).lowercase(Locale.ROOT)
    }

    private fun quote(path: String): String = "\"$path\""

    /// 与 Dart `num.round()` 一致：没有更近整数时向远离零的方向取整。
    private fun roundDart(v: Double): Int =
        if (v >= 0) floor(v + 0.5).toInt() else ceil(v - 0.5).toInt()
}
