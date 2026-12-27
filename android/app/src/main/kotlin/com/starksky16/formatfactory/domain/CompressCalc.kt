package com.starksky16.formatfactory.domain

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/// 视频压缩 / 裁剪 / 分段的纯计算函数。
///
/// 全部无副作用、不碰 FFmpeg，方便单测：
///   - parseClockInput     容错解析用户输入的起止时间
///   - effectiveDuration   裁剪后的有效时长（越界夹取、非法回退）
///   - calcVideoBitrateKbps 按目标体积反推视频码率（两遍编码用）
///   - segmentBounds       按每段时长切分段边界（可与裁剪叠加）

/// 解析用户输入的时间："1:23:45"=时:分:秒、"12:34"=分:秒、"90"=纯秒。
/// 支持小数秒与首尾空白；任何非法输入（负数、非数字、段数>3）返回 null。
fun parseClockInput(input: String): Double? {
    val text = input.trim()
    if (text.isEmpty()) return null
    val parts = text.split(':')
    if (parts.size > 3) return null
    var seconds = 0.0
    for (raw in parts) {
        val v = raw.trim().toDoubleOrNull()
        if (v == null || v < 0) return null
        seconds = seconds * 60 + v
    }
    return seconds
}

/// 裁剪后的有效时长（秒）。
///
/// 规则：
///   - 起止输入各自解析，非法的一边直接忽略（当作没填）
///   - start 夹取到 [0, 源时长]，end 夹取到 [start, 源时长]
///   - 夹取后 end <= start（整体越界或倒序）视为裁剪无效 → 回退源时长
fun effectiveDuration(
    sourceDuration: Double,
    trimStart: String? = null,
    trimEnd: String? = null,
): Double {
    if (sourceDuration <= 0) return 0.0
    val start = parseClockInput(trimStart ?: "")
    val end = parseClockInput(trimEnd ?: "")
    val s = (start ?: 0.0).coerceIn(0.0, sourceDuration)
    val e = (end ?: sourceDuration).coerceIn(s, sourceDuration)
    val dur = e - s
    return if (dur > 0) dur else sourceDuration
}

/// 视频码率估算内核：目标字节×8 ÷ 时长 ÷ 1000 × (1−2% 封装开销) − 音频码率。
private fun videoKbpsOf(targetBytes: Int, durationSeconds: Double, audioKbps: Int): Double {
    val totalKbps = targetBytes.toDouble() * 8 / durationSeconds / 1000
    return totalKbps * 0.98 - audioKbps
}

/// 与 Dart `num.round()` 一致：没有更近整数时向远离零的方向取整。
private fun roundDart(v: Double): Int =
    if (v >= 0) floor(v + 0.5).toInt() else ceil(v - 0.5).toInt()

/// 同 [calcVideoBitrateKbps]，但同时给出最终选定的音频码率档位
///（128k 或降档后的 64k），供命令拼装直接使用。
data class Bitrates(val videoKbps: Int, val audioKbps: Int)

/// 按目标体积反推视频码率（kbps），两遍编码的 -b:v 用。
///
/// 估算式见 [videoKbpsOf]；视频码率不足 300k 时音频自动降为 64k 再算一次；
/// 仍不足 100k 说明"目标体积太小"，返回 null（由调用方报错，不出垃圾文件）。
fun calcVideoBitrateKbps(
    targetBytes: Int,
    durationSeconds: Double,
    audioKbps: Int = 128,
): Int? = calcBitrates(
    targetBytes = targetBytes,
    durationSeconds = durationSeconds,
    baseAudioKbps = audioKbps,
)?.videoKbps

/// 按目标体积反推视频码率，并给出最终选定的音频码率档位。
fun calcBitrates(
    targetBytes: Int,
    durationSeconds: Double,
    baseAudioKbps: Int = 128,
): Bitrates? {
    if (targetBytes <= 0 || durationSeconds <= 0) return null
    var video = videoKbpsOf(targetBytes, durationSeconds, baseAudioKbps)
    var audio = baseAudioKbps
    if (video < 300 && audio > 64) {
        video = videoKbpsOf(targetBytes, durationSeconds, 64) // 音频降档，把码率留给画面
        audio = 64
    }
    if (video < 100) return null // 目标体积太小，压出来没法看
    return Bitrates(videoKbps = roundDart(video), audioKbps = audio)
}

/// 压缩页"目标体积"的默认预填值：约源体积的 40%，向上取整 MB。
/// bytes <= 0（读不到体积）返回 null，界面留空让用户自己填。
fun defaultTargetMB(bytes: Int): Int? {
    if (bytes <= 0) return null
    val mb = ceil(bytes * 0.4 / (1024 * 1024)).toInt()
    return if (mb < 1) 1 else mb
}

/// 压缩效果文案："312 MB → 49.8 MB（−84%）"。
/// 输出体积读不到（<=0）时只显示前半段。
fun compressEffectText(inputBytes: Int, outputBytes: Int): String {
    if (inputBytes <= 0) return ""
    val before = "${formatBytes(inputBytes)} →"
    if (outputBytes <= 0) return "$before ?"
    val pct = roundDart((1 - outputBytes.toDouble() / inputBytes) * 100)
    return "$before ${formatBytes(outputBytes)}（−$pct%）"
}

/// 一段的起止时间（秒，相对源文件）。
data class SegmentRange(val start: Double, val end: Double)

/// 按"每段时长"把视频切成 N 段，返回每段 [start, end) 的边界。
///
///   - 先按 [effectiveDuration] 应用裁剪，再在裁剪区间内等分（先裁再分）
///   - 段数 = ceil(有效时长 ÷ 段秒)，末段为余量（可短于段秒）
///   - 段秒 <= 0 或时长 <= 0 属非法输入，返回空列表
fun segmentBounds(
    durationSeconds: Double,
    segmentSeconds: Double,
    trimStart: String? = null,
    trimEnd: String? = null,
): List<SegmentRange> {
    if (segmentSeconds <= 0 || durationSeconds <= 0) return emptyList()
    // 裁剪区间的绝对起点（夹取后），有效时长见 effectiveDuration
    val start = parseClockInput(trimStart ?: "") ?: 0.0
    val s = start.coerceIn(0.0, durationSeconds)
    val eff = effectiveDuration(
        sourceDuration = durationSeconds,
        trimStart = trimStart,
        trimEnd = trimEnd,
    )
    if (eff <= 0) return emptyList()

    // 段数：remux 粗切产物的容器时长带毫秒溢出（如 600.003628），ceil 会
    // 凭空多算一个"超界尾段"，该段 -ss 超界 + -c copy 只会产出乱时间戳
    // 垃圾文件（实测复现）。下面按"近零残段"统一丢弃。
    val count = ceil(eff / segmentSeconds).toInt()
    val segs = mutableListOf<SegmentRange>()
    for (i in 0 until count) {
        val segStart = s + i * segmentSeconds
        val segEnd = (segStart + segmentSeconds).coerceIn(s, s + eff)
        segs.add(SegmentRange(start = segStart, end = segEnd))
    }
    // 丢弃近零残段（有效时长不足 1s 或段秒的 1%）：毫秒级尾段切出来
    // 也是垃圾文件；正常场景（如 32 分钟末段 2 分钟）不受影响
    val minSeg = max(1.0, segmentSeconds * 0.01)
    segs.removeAll { it.end - it.start < minSeg }
    return segs
}
