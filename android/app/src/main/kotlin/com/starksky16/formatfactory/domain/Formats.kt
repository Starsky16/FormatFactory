package com.starksky16.formatfactory.domain

/// ============================================================
/// 格式预设目录 —— "想改支持哪些格式"就看这一个文件（以及 formats_*_data 数据文件）。
///
/// 每种目标格式 = 一个 FormatPreset：
///   - name / extension      显示名与扩展名
///   - fields                转换设置页上要展示的参数下拉框
///   - buildArgs             如何把用户设置翻译成 FFmpeg 参数
/// ============================================================

/// 参数控件类型：choice = 下拉框；number = 数字输入框（留空=自动）。
enum class FieldType { CHOICE, NUMBER }

/// 一个可调参数项（在转换设置页渲染成下拉框或数字输入框）。
class OptionField private constructor(
    val key: SettingKey,
    val label: String,
    val type: FieldType,
    val options: List<String>,
    val help: String?,
    val min: Int?,
    val max: Int?,
    val unit: String?,
    val defaultValue: Int?,
) {
    /// 界面初始值：下拉框取第一个选项；数字框取默认值（可能为空）。
    val initialValue: String
        get() = if (type == FieldType.NUMBER) defaultValue?.toString() ?: "" else options.first()

    companion object {
        fun choice(key: SettingKey, label: String, options: List<String>, help: String? = null): OptionField =
            OptionField(key, label, FieldType.CHOICE, options, help, null, null, null, null)

        fun number(
            key: SettingKey,
            label: String,
            help: String? = null,
            min: Int? = null,
            max: Int? = null,
            unit: String? = null,
            defaultValue: Int? = null,
        ): OptionField = OptionField(key, label, FieldType.NUMBER, emptyList(), help, min, max, unit, defaultValue)
    }
}

/// 一个目标格式（视频/音频/图片都适用）。
class FormatPreset(
    val id: String,
    val kind: MediaKind,
    val name: String,
    val extension: String,
    val description: String,
    val fields: List<OptionField> = emptyList(),
    val buildArgs: (ConvertSettings) -> List<String>,
    val extFn: ((ConvertSettings) -> String)? = null,
) {
    /// 最终输出扩展名。
    fun outExt(s: ConvertSettings): String = extFn?.invoke(s) ?: extension
}

// ---------- 各预设通用的下拉选项 ----------

val kResolutionOptions = listOf("原始尺寸", "1920 宽", "1280 宽", "854 宽", "640 宽")
val kAudioBitrateOptions = listOf("自动", "320k", "256k", "192k", "128k", "96k")
val kSampleRateOptions = listOf("自动", "48000", "44100")
val kChannelsOptions = listOf("自动", "双声道", "单声道")

val kVideoEncoderOptions = listOf("H.264 (libx264)", "H.265 (libx265)", "VP9 (libvpx-vp9)")
val kAudioEncoderOptions = listOf("AAC", "MP3 (libmp3lame)", "Opus", "Vorbis (OGG)", "FLAC", "WAV (PCM)")
val kVideoContainerOptions = listOf("MP4", "MKV", "MOV", "WebM", "AVI", "FLV", "3GP")
val kAudioContainerOptions = listOf("M4A (AAC)", "MP3", "Opus", "OGG (Vorbis)", "FLAC", "WAV")
val kImageContainerOptions = listOf("JPG", "PNG", "WebP", "BMP", "TIFF", "GIF")

// ---------- 各预设要展示的“参数项”公共定义 ----------

val fieldResolution = OptionField.choice(
    SettingKey.RESOLUTION,
    "画面尺寸",
    kResolutionOptions,
    help = "选择输出画面最大宽度，高度按原比例自动缩放；\"原始尺寸\"不改动画面。",
)

val fieldVideoQuality = OptionField.number(
    SettingKey.VIDEO_QUALITY,
    "视频质量 (CRF)",
    help = "CRF 控制画质与文件大小的平衡：数值越小越清晰、文件越大；常用 18~28，默认 23，留空则由编码器决定。",
    min = 0,
    max = 51,
    defaultValue = 23,
)

val fieldAudioBitrate = OptionField.choice(
    SettingKey.AUDIO_BITRATE,
    "音频码率",
    kAudioBitrateOptions,
    help = "码率越高音质越好、文件越大；\"自动\"按格式默认值。",
)

val fieldSampleRate = OptionField.choice(
    SettingKey.SAMPLE_RATE,
    "采样率",
    kSampleRateOptions,
    help = "声音每秒采样次数；44100(CD音质)/48000(视频常用)，一般用 44100 即可。",
)

val fieldChannels = OptionField.choice(
    SettingKey.CHANNELS,
    "声道",
    kChannelsOptions,
    help = "双声道=立体声；单声道适合语音/减小体积。",
)

val fieldImageQuality = OptionField.number(
    SettingKey.IMAGE_QUALITY,
    "图片质量",
    help = "1~100 的压缩质量：越大越清晰、文件越大；仅对 JPG / WebP 生效。",
    min = 1,
    max = 100,
    defaultValue = 80,
)

val fieldVideoBitrate = OptionField.number(
    SettingKey.VIDEO_BITRATE,
    "视频码率 (kbps)",
    help = "固定码率模式：直接指定每秒数据量（如 2500≈2.5Mbps）。留空则使用上方 CRF 质量模式。",
    min = 100,
    max = 200000,
)

val fieldFrameRate = OptionField.number(
    SettingKey.FRAME_RATE,
    "帧率 (fps)",
    help = "每秒画面帧数：越高越流畅、文件越大。24/25/30 常用，留空保持源帧率。",
    min = 1,
    max = 120,
)

val fieldVideoEncoder = OptionField.choice(
    SettingKey.VIDEO_ENCODER,
    "视频编码器",
    kVideoEncoderOptions,
    help = "H.264：兼容性最好；H.265：同画质体积更小，老设备可能播不了；VP9：适合网页（WebM）。",
)

val fieldAudioEncoder = OptionField.choice(
    SettingKey.AUDIO_ENCODER,
    "音频编码器",
    kAudioEncoderOptions,
    help = "AAC 最通用；MP3 兼容最广；Opus 低码率高音质；FLAC/WAV 无损体积大。",
)

val fieldContainer = OptionField.choice(
    SettingKey.CONTAINER,
    "封装格式",
    kVideoContainerOptions,
    help = "封装容器决定输出扩展名（MP4/MKV 最常用）。注意与所选编码器兼容：VP9 建议配 WebM。",
)

val fieldRemuxContainer = OptionField.choice(
    SettingKey.CONTAINER,
    "目标容器",
    kVideoContainerOptions,
    help = "只换封装、不重新编码，因此必须与源流兼容：MP4/MKV 最保险；WebM 只收 VP8/VP9/AV1；AVI/FLV/3GP 只收 H.264 系列。",
)

val fieldContainerImage = OptionField.choice(
    SettingKey.CONTAINER,
    "图片格式",
    kImageContainerOptions,
    help = "目标图片格式：JPG 有损体积小；PNG 无损带透明；WebP 网页友好；BMP/TIFF 体积大。",
)

// ---------- 通用参数翻译助手 ----------

/// "1920 宽" -> FFmpeg 缩放滤镜；返回 null 表示不缩放。
fun resolutionToVf(s: ConvertSettings): String? {
    val width = when (s.of(SettingKey.RESOLUTION)) {
        "1920 宽" -> "1920"
        "1280 宽" -> "1280"
        "854 宽" -> "854"
        "640 宽" -> "640"
        else -> null
    } ?: return null
    // -2 表示高度按原比例自动计算并保持为偶数（H.264 要求）
    return "scale=$width:-2"
}

/// 视频质量 -> CRF 数值（留空/非法时用 23 编码器默认值）。
fun videoQualityCrf(s: ConvertSettings): Int {
    val v = s.of(SettingKey.VIDEO_QUALITY).trim().toIntOrNull() ?: return 23
    return v.coerceIn(0, 51)
}

/// 音频通用参数（码率/采样率/声道），全是“自动”时返回 null。
fun audioCommonArgs(s: ConvertSettings): List<String>? {
    val args = mutableListOf<String>()
    val br = s.of(SettingKey.AUDIO_BITRATE)
    if (br != "自动") args.addAll(listOf("-b:a", br))
    val sr = s.of(SettingKey.SAMPLE_RATE)
    if (sr != "自动") args.addAll(listOf("-ar", sr))
    when (s.of(SettingKey.CHANNELS)) {
        "双声道" -> args.addAll(listOf("-ac", "2"))
        "单声道" -> args.addAll(listOf("-ac", "1"))
    }
    return if (args.isEmpty()) null else args
}

/// 图片质量 1~100（留空用 80）。
fun imageQualityOf(s: ConvertSettings): Int {
    val v = s.of(SettingKey.IMAGE_QUALITY).trim().toIntOrNull() ?: return 80
    return v.coerceIn(1, 100)
}

/// 图片质量(1~100) -> JPG 的 -q:v（1~8，数字越小越清晰）。
fun imageJpegQ(quality: Int): Int = ((100 - quality) / 15 + 1).coerceIn(1, 8)

/// 给参数列表追加画面缩放（若选了非原始尺寸）。
fun appendScale(args: MutableList<String>, s: ConvertSettings) {
    val vf = resolutionToVf(s)
    if (vf != null) args.addAll(listOf("-vf", vf))
}

/// 追加缩放 + 帧率合成的一个 -vf（自定义用）。
fun appendVf(args: MutableList<String>, s: ConvertSettings) {
    val parts = mutableListOf<String>()
    val scale = resolutionToVf(s)
    if (scale != null) parts.add(scale)
    val fps = s.of(SettingKey.FRAME_RATE).trim().toIntOrNull()
    if (fps != null && fps > 0) parts.add("fps=$fps")
    if (parts.isNotEmpty()) args.addAll(listOf("-vf", parts.joinToString(",")))
}

/// 视频码率参数：填了固定码率(kbps)则用 -b:v，否则用 -crf 质量模式。
fun appendVideoRate(args: MutableList<String>, s: ConvertSettings, crfOffset: Int = 0) {
    val br = s.of(SettingKey.VIDEO_BITRATE).trim().toIntOrNull()
    if (br != null && br > 0) {
        args.addAll(listOf("-b:v", "${br}k"))
    } else {
        args.addAll(listOf("-crf", "${videoQualityCrf(s) + crfOffset}"))
    }
}

// ---------- “自定义”预设的翻译函数与扩展名映射 ----------

/// 自定义视频：根据用户选的所有参数拼出 FFmpeg 参数。
fun customVideoArgs(s: ConvertSettings): List<String> {
    val args = mutableListOf<String>()
    val enc = s.of(SettingKey.VIDEO_ENCODER)
    when {
        enc.contains("H.265") -> args.addAll(listOf("-c:v", "libx265"))
        enc.contains("VP9") -> args.addAll(listOf("-c:v", "libvpx-vp9", "-row-mt", "1"))
        else -> args.addAll(listOf("-c:v", "libx264", "-preset", "medium"))
    }
    args.addAll(listOf("-pix_fmt", "yuv420p")) // 全设备兼容的像素格式

    appendVf(args, s) // 画面缩放 + 帧率
    appendVideoRate(args, s) // CRF 或固定码率

    val aenc = s.of(SettingKey.AUDIO_ENCODER)
    val isWebm = s.of(SettingKey.CONTAINER) == "WebM"
    when {
        aenc.contains("Opus") || isWebm -> args.addAll(listOf("-c:a", "libopus"))
        aenc.contains("MP3") -> args.addAll(listOf("-c:a", "libmp3lame"))
        aenc.contains("FLAC") -> args.addAll(listOf("-c:a", "flac"))
        aenc.contains("Vorbis") -> args.addAll(listOf("-c:a", "libvorbis"))
        else -> args.addAll(listOf("-c:a", "aac")) // 默认 AAC
    }
    audioCommonArgs(s)?.let { args.addAll(it) }
    // MP4/MOV 家族补 +faststart：与内置 MP4 预设保持一致（边下边播）
    if (isMovContainer(s)) args.addAll(listOf("-movflags", "+faststart"))
    return args
}

/// 容器是否属于 MP4/MOV 家族（`-movflags +faststart` 只对它们有意义）。
fun isMovContainer(s: ConvertSettings): Boolean {
    val c = s.of(SettingKey.CONTAINER)
    return c == "MP4" || c == "MOV"
}

/// 自定义视频：封装格式 -> 输出扩展名。
fun videoContainerExt(s: ConvertSettings): String = when (s.of(SettingKey.CONTAINER)) {
    "MKV" -> "mkv"
    "MOV" -> "mov"
    "WebM" -> "webm"
    "AVI" -> "avi"
    "FLV" -> "flv"
    "3GP" -> "3gp"
    else -> "mp4"
}

data class CustomAudioResult(val ext: String, val args: List<String>)

/// 自定义音频：编码器 -> FFmpeg 参数与扩展名。
fun customAudioResult(s: ConvertSettings): CustomAudioResult {
    val enc = s.of(SettingKey.AUDIO_ENCODER)
    val (ext, codec) = when (enc) {
        "MP3 (libmp3lame)" -> "mp3" to listOf("-c:a", "libmp3lame")
        "Opus" -> "opus" to listOf("-c:a", "libopus", "-f", "ogg")
        "Vorbis (OGG)" -> "ogg" to listOf("-c:a", "libvorbis")
        "FLAC" -> "flac" to listOf("-c:a", "flac")
        "WAV (PCM)" -> "wav" to listOf("-c:a", "pcm_s16le")
        else -> "m4a" to listOf("-c:a", "aac")
    }
    // -vn：音频输出统一丢弃视频流（输入是视频时只取音轨）
    val args = mutableListOf("-vn")
    args.addAll(codec)
    audioCommonArgs(s)?.let { args.addAll(it) }
    return CustomAudioResult(ext, args)
}

/// 自定义图片：容器 -> 扩展名。
fun imageContainerExt(s: ConvertSettings): String = when (s.of(SettingKey.CONTAINER)) {
    "PNG" -> "png"
    "WebP" -> "webp"
    "BMP" -> "bmp"
    "TIFF" -> "tiff"
    "GIF" -> "gif"
    else -> "jpg"
}

/// 自定义图片：根据容器拼 FFmpeg 参数。
fun customImageArgs(s: ConvertSettings): List<String> {
    val container = s.of(SettingKey.CONTAINER)
    val args = mutableListOf<String>()
    val isStatic = container != "GIF" // GIF 支持动图，不强制取单帧
    if (isStatic) args.addAll(listOf("-frames:v", "1"))
    appendVf(args, s)
    when (container) {
        "PNG" -> args.addAll(listOf("-c:v", "png"))
        "WebP" -> args.addAll(listOf("-c:v", "libwebp", "-quality", "${imageQualityOf(s)}"))
        "BMP" -> args.addAll(listOf("-c:v", "bmp"))
        "TIFF" -> args.addAll(listOf("-c:v", "tiff"))
        "GIF" -> args.addAll(listOf("-c:v", "gif"))
        else -> args.addAll(listOf("-c:v", "mjpeg", "-q:v", "${imageJpegQ(imageQualityOf(s))}"))
    }
    return args
}
