package com.starksky16.formatfactory.domain

/// 按分段设置把 [base] 展开成多个任务（入队前调用）。
///
/// 填了 segmentMinutes（每段分钟数）时按 [segmentBounds] 切段：
///   - 每段生成一个任务，各自覆写 trimStart/trimEnd，输出名加 `_partN`
///   - 压缩任务（video_compress）把目标体积按段均分（余数给前几段）
/// 未填分段、段秒非法、无源时长或只切出 1 段时，原样返回 [base]。
fun expandSegments(base: ConvertTask): List<ConvertTask> {
    val minutes = base.settings.of(SettingKey.SEGMENT_MINUTES).trim().toDoubleOrNull()
    if (minutes == null || minutes <= 0) return listOf(base)
    val segs = segmentBounds(
        durationSeconds = base.inputDurationSeconds ?: 0.0,
        segmentSeconds = minutes * 60,
        trimStart = base.settings.of(SettingKey.TRIM_START),
        trimEnd = base.settings.of(SettingKey.TRIM_END),
    )
    if (segs.size <= 1) return listOf(base)

    val isCompress = base.presetId == FfmpegEngine.COMPRESS_PRESET_ID
    val targetMB = base.settings.of(SettingKey.TARGET_VOLUME_MB).trim().toIntOrNull()
    val n = segs.size

    return segs.mapIndexed { i, seg ->
        // 余数给前几段：targetMB 先均分，再给前 targetMB % n 段各加 1
        val perVolumeMB =
            if (isCompress && targetMB != null && targetMB > 0) {
                (targetMB / n + if (i < targetMB % n) 1 else 0).coerceIn(1, targetMB)
            } else {
                null
            }
        segmentTask(base, seg, part = i + 1, perVolumeMB = perVolumeMB)
    }
}

/// 生成一个分段任务：覆写裁剪边界与（可选）每段目标体积。
private fun segmentTask(
    base: ConvertTask,
    seg: SegmentRange,
    part: Int,
    perVolumeMB: Int?,
): ConvertTask {
    val values = base.settings.values.toMutableMap()
    values[SettingKey.TRIM_START] = formatClock(seg.start)
    values[SettingKey.TRIM_END] = formatClock(seg.end)
    if (perVolumeMB != null) {
        values[SettingKey.TARGET_VOLUME_MB] = "$perVolumeMB"
    }
    return base.copy(
        // id 必须唯一：_patch / 取消 / 历史都按 id 找任务
        id = "${base.id}_p$part",
        settings = ConvertSettings(values),
        outputPath = partPath(base.outputPath, part),
        // 展开出的分段任务从排队状态开始
        status = TaskStatus.QUEUED,
        progress = 0.0,
        error = null,
    )
}

/// '/out/a.mp4' + 2 -> '/out/a_part2.mp4'（无扩展名时追加在尾部）。
fun partPath(path: String, part: Int): String {
    val dot = path.lastIndexOf('.')
    val slash = path.lastIndexOf('/')
    if (dot < 0 || dot < slash) return "${path}_part$part"
    return "${path.substring(0, dot)}_part$part${path.substring(dot)}"
}

/// 重试前的状态还原（纯函数，便于测试）：清空错误、进度归零、回到排队中。
///
/// 脱壳任务额外把 [ConvertTask.outputPath] 从"真实产物文件"还原成
/// [ConvertTask.unlockDestDir]（输出目录）——解密成功时 [outputPath] 已被改写成
/// 产物文件，若不还原，重试会把文件路径当目录传给原生解密器而再次失败。
fun resetForRetry(task: ConvertTask): ConvertTask = task.copy(
    status = TaskStatus.QUEUED,
    progress = 0.0,
    error = null,
    outputPath = task.unlockDestDir ?: task.outputPath,
)

/// 解密成功后把产物路径合并进任务（纯函数，便于测试）。
///
/// ⚠️ 调用方必须以 [current]（state 里的**实时**任务对象）为基底合并，并
/// **保留其 status**；绝不能用入口的旧快照整体覆盖——快照的 status
/// 还是"排队中"，打回去会让任务在"搬运到目标"的 await 窗口里看起来重新
/// 排队，被队列二次拉起反复重跑（表现为任务在"完成/进行中"横跳、
/// CPU 反复解密发烫）。
fun mergeUnlockResult(current: ConvertTask, productPath: String): ConvertTask =
    current.copy(outputPath = productPath, progress = 1.0)
