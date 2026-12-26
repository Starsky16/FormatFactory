package com.starksky16.formatfactory.domain

/// ============================================================
/// 内置【视频】输出格式清单。想加一种视频格式：复制下面任意一条 FormatPreset 改参数即可。
/// 每个 preset 的 buildArgs 决定 FFmpeg 编码命令。
/// ============================================================

val videoPresets: List<FormatPreset> = listOf(
    FormatPreset(
        id = "mp4_h264",
        kind = MediaKind.VIDEO,
        name = "MP4",
        extension = "mp4",
        description = "最通用：手机 / 电脑 / 网页都能播（H.264）",
        fields = listOf(fieldResolution, fieldVideoQuality),
        buildArgs = { s ->
            val args = mutableListOf(
                "-c:v", "libx264",
                "-preset", "medium",
                "-crf", "${videoQualityCrf(s)}",
                "-pix_fmt", "yuv420p",
            )
            appendScale(args, s)
            args.addAll(
                listOf(
                    "-c:a", "aac",
                    "-b:a", "128k",
                    "-movflags", "+faststart",
                )
            )
            args
        },
    ),
    FormatPreset(
        id = "mp4_hevc",
        kind = MediaKind.VIDEO,
        name = "MP4 (HEVC)",
        extension = "mp4",
        description = "H.265 编码：同画质体积更小，老设备可能播不了",
        fields = listOf(fieldResolution, fieldVideoQuality),
        buildArgs = { s ->
            val args = mutableListOf(
                "-c:v", "libx265",
                "-crf", "${videoQualityCrf(s)}",
                "-pix_fmt", "yuv420p",
                "-tag:v", "hvc1",
            )
            appendScale(args, s)
            args.addAll(listOf("-c:a", "aac", "-b:a", "128k", "-movflags", "+faststart"))
            args
        },
    ),
    FormatPreset(
        id = "mkv_hevc",
        kind = MediaKind.VIDEO,
        name = "MKV",
        extension = "mkv",
        description = "Matroska 封装：适合收藏（H.265）",
        fields = listOf(fieldResolution, fieldVideoQuality),
        buildArgs = { s ->
            val args = mutableListOf(
                "-c:v", "libx265",
                "-crf", "${videoQualityCrf(s)}",
                "-pix_fmt", "yuv420p",
            )
            appendScale(args, s)
            args.addAll(listOf("-c:a", "aac", "-b:a", "128k"))
            args
        },
    ),
    FormatPreset(
        id = "avi_xvid",
        kind = MediaKind.VIDEO,
        name = "AVI",
        extension = "avi",
        description = "老式兼容格式（Xvid），适合老设备 / 老软件",
        fields = listOf(fieldResolution, fieldVideoQuality),
        buildArgs = { s ->
            val args = mutableListOf("-c:v", "libxvid", "-q:v", "4")
            appendScale(args, s)
            args.addAll(listOf("-c:a", "libmp3lame", "-b:a", "128k"))
            args
        },
    ),
    FormatPreset(
        id = "mov_h264",
        kind = MediaKind.VIDEO,
        name = "MOV",
        extension = "mov",
        description = "Apple QuickTime 格式（H.264）",
        fields = listOf(fieldResolution, fieldVideoQuality),
        buildArgs = { s ->
            val args = mutableListOf(
                "-c:v", "libx264",
                "-crf", "${videoQualityCrf(s)}",
                "-pix_fmt", "yuv420p",
            )
            appendScale(args, s)
            args.addAll(listOf("-c:a", "aac", "-b:a", "128k"))
            args
        },
    ),
    FormatPreset(
        id = "webm_vp9",
        kind = MediaKind.VIDEO,
        name = "WebM",
        extension = "webm",
        description = "网页通用（VP9 + Opus），压缩率高",
        fields = listOf(fieldResolution, fieldVideoQuality),
        buildArgs = { s ->
            // VP9：用 CRF 控制质量，数值区间整体比 H.264 大，因此在 H.264 基础上 +8
            val crf = videoQualityCrf(s) + 8
            val args = mutableListOf(
                "-c:v", "libvpx-vp9",
                "-crf", "$crf",
                "-b:v", "0",
                "-row-mt", "1",
            )
            appendScale(args, s)
            args.addAll(listOf("-c:a", "libopus", "-b:a", "96k"))
            args
        },
    ),
    FormatPreset(
        id = "flv_h264",
        kind = MediaKind.VIDEO,
        name = "FLV",
        extension = "flv",
        description = "老式流媒体格式（H.264），兼容老播放器",
        fields = listOf(fieldResolution, fieldVideoQuality),
        buildArgs = { s ->
            val args = mutableListOf(
                "-c:v", "libx264",
                "-crf", "${videoQualityCrf(s)}",
                "-pix_fmt", "yuv420p",
            )
            appendScale(args, s)
            args.addAll(listOf("-c:a", "aac", "-b:a", "128k", "-f", "flv"))
            args
        },
    ),
    FormatPreset(
        id = "3gp_h264",
        kind = MediaKind.VIDEO,
        name = "3GP",
        extension = "3gp",
        description = "老手机视频格式，体积小画质一般",
        fields = listOf(fieldResolution),
        buildArgs = { s ->
            val args = mutableListOf(
                "-c:v", "libx264",
                "-profile:v", "baseline",
                "-level", "3.0",
            )
            appendScale(args, s)
            args.addAll(listOf("-c:a", "aac", "-b:a", "64k"))
            args
        },
    ),
    FormatPreset(
        id = "gif_anim",
        kind = MediaKind.VIDEO,
        name = "GIF",
        extension = "gif",
        description = "转成 GIF 动图（文件偏大）",
        fields = listOf(fieldResolution),
        buildArgs = { s ->
            // 抽帧降到 12fps 以减小体积
            val vfParts = mutableListOf("fps=12")
            resolutionToVf(s)?.let { vfParts.add(it) }
            val args = mutableListOf("-vf", vfParts.joinToString(","))
            args.addAll(listOf("-c:v", "gif"))
            args
        },
    ),
    // 仅换容器：不重新编码，只换封装（remux）
    FormatPreset(
        id = "video_remux",
        kind = MediaKind.VIDEO,
        name = "仅换容器",
        extension = "mp4",
        description = "不重新编码，只把原有的音视频流原样装进新容器：秒级完成、画质零损失。" +
            "要求源编码与目标容器兼容（如 H.264+AAC → MP4/MKV），且不保留字幕/封面",
        fields = listOf(fieldRemuxContainer),
        buildArgs = { s ->
            val args = mutableListOf(
                "-map", "0:v?",
                "-map", "0:a?",
                "-c", "copy",
            )
            // MP4/MOV 家族加 +faststart，与内置 MP4 预设行为一致
            if (isMovContainer(s)) args.addAll(listOf("-movflags", "+faststart"))
            args
        },
        extFn = { s -> videoContainerExt(s) },
    ),
    // 自定义：上面所有参数 + 编码器/封装自由组合
    FormatPreset(
        id = "video_custom",
        kind = MediaKind.VIDEO,
        name = "自定义",
        extension = "mp4",
        description = "自由组合全部参数：编码器、封装、尺寸、帧率、码率、音频…" +
            "（请留意编码器与封装需兼容，如 VP9 建议配 WebM）",
        fields = listOf(
            fieldContainer,
            fieldVideoEncoder,
            fieldResolution,
            fieldFrameRate,
            fieldVideoQuality,
            fieldVideoBitrate,
            fieldAudioEncoder,
            fieldAudioBitrate,
            fieldSampleRate,
            fieldChannels,
        ),
        buildArgs = { s -> customVideoArgs(s) },
        extFn = { s -> videoContainerExt(s) },
    ),
)
