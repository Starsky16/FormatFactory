package com.starksky16.formatfactory.domain

/// ============================================================
/// 按媒体类别取“该类别支持的输出格式清单”。
/// 想加格式就打开对应的 formats_*_data 文件，照着现有一条复制修改即可。
/// ============================================================

fun presetsFor(kind: MediaKind): List<FormatPreset> = when (kind) {
    MediaKind.VIDEO -> videoPresets
    MediaKind.AUDIO -> audioPresets
    MediaKind.IMAGE -> imagePresets
}

/// 按 id 在某个类别里找格式（找不到返回 null，调用方应兜底）。
fun presetById(kind: MediaKind, id: String): FormatPreset? = presetsFor(kind).firstOrNull { it.id == id }
