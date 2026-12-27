package com.starksky16.formatfactory.domain

/// ============================================================
/// 内置【图片】输出格式清单。添加格式同样复制一条改参数即可。
/// ============================================================

val imagePresets: List<FormatPreset> = listOf(
    FormatPreset(
        id = "img_jpg",
        kind = MediaKind.IMAGE,
        name = "JPG",
        extension = "jpg",
        description = "通用照片格式，体积小（有损压缩）",
        fields = listOf(fieldResolution, fieldImageQuality),
        buildArgs = { s ->
            val args = mutableListOf("-frames:v", "1")
            appendScale(args, s)
            args.addAll(listOf("-c:v", "mjpeg", "-q:v", "${imageJpegQ(imageQualityOf(s))}"))
            args
        },
    ),
    FormatPreset(
        id = "img_png",
        kind = MediaKind.IMAGE,
        name = "PNG",
        extension = "png",
        description = "无损格式，支持透明通道",
        fields = listOf(fieldResolution),
        buildArgs = { s ->
            val args = mutableListOf("-frames:v", "1")
            appendScale(args, s)
            args.addAll(listOf("-c:v", "png"))
            args
        },
    ),
    FormatPreset(
        id = "img_webp",
        kind = MediaKind.IMAGE,
        name = "WebP",
        extension = "webp",
        description = "现代网页图片格式，体积小",
        fields = listOf(fieldResolution, fieldImageQuality),
        buildArgs = { s ->
            val args = mutableListOf("-frames:v", "1")
            appendScale(args, s)
            args.addAll(listOf("-c:v", "libwebp", "-quality", "${imageQualityOf(s)}"))
            args
        },
    ),
    FormatPreset(
        id = "img_bmp",
        kind = MediaKind.IMAGE,
        name = "BMP",
        extension = "bmp",
        description = "老式位图格式，体积极大",
        fields = listOf(fieldResolution),
        buildArgs = { s ->
            val args = mutableListOf("-frames:v", "1")
            appendScale(args, s)
            args.addAll(listOf("-c:v", "bmp"))
            args
        },
    ),
    FormatPreset(
        id = "img_tiff",
        kind = MediaKind.IMAGE,
        name = "TIFF",
        extension = "tiff",
        description = "印刷 / 扫描常用无损格式",
        fields = listOf(fieldResolution),
        buildArgs = { s ->
            val args = mutableListOf("-frames:v", "1")
            appendScale(args, s)
            args.addAll(listOf("-c:v", "tiff"))
            args
        },
    ),
    FormatPreset(
        id = "img_gif",
        kind = MediaKind.IMAGE,
        name = "GIF",
        extension = "gif",
        description = "简单动图格式；静态图会转成单帧",
        fields = listOf(fieldResolution),
        buildArgs = { s ->
            val vfParts = mutableListOf("fps=12")
            resolutionToVf(s)?.let { vfParts.add(it) }
            val args = mutableListOf("-vf", vfParts.joinToString(","))
            args.addAll(listOf("-c:v", "gif"))
            args
        },
    ),
    // 自定义：自由选择图片格式 + 尺寸 + 质量
    FormatPreset(
        id = "img_custom",
        kind = MediaKind.IMAGE,
        name = "自定义",
        extension = "jpg",
        description = "自由选择图片格式、尺寸与质量（JPG/PNG/WebP/BMP/TIFF/GIF）",
        fields = listOf(
            fieldContainerImage,
            fieldResolution,
            fieldImageQuality,
        ),
        buildArgs = { s -> customImageArgs(s) },
        extFn = { s -> imageContainerExt(s) },
    ),
)
