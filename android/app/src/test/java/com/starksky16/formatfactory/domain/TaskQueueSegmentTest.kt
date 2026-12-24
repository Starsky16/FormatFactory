package com.starksky16.formatfactory.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/// 分段入队展开逻辑测试：填了 segmentMinutes 的任务在入队时
/// 展开成 N 个带各自 trimStart/trimEnd 的任务；压缩任务每段均分目标体积。
class TaskQueueSegmentTest {

    private fun base(
        presetId: String = "mp4_h264",
        values: Map<SettingKey, String> = emptyMap(),
        duration: Double? = 1920.0,
        output: String = "/out/a.mp4",
    ): ConvertTask = ConvertTask(
        id = "t1",
        kind = MediaKind.VIDEO,
        inputPath = "/in/a.avi",
        inputName = "a.avi",
        presetId = presetId,
        presetName = presetId,
        settings = ConvertSettings(values),
        outputPath = output,
        createdAt = 0L,
        inputDurationSeconds = duration,
    )

    // ---------- expandSegments ----------

    @Test
    fun noSegmentSettingReturnsSameTask() {
        val t = base()
        assertSame(t, expandSegments(t).single())
    }

    @Test
    fun invalidSegmentOrNoDurationReturnsSame() {
        val t0 = base(values = mapOf(SettingKey.SEGMENT_MINUTES to "0"))
        assertSame(t0, expandSegments(t0).single())
        val tNeg = base(values = mapOf(SettingKey.SEGMENT_MINUTES to "-3"))
        assertSame(tNeg, expandSegments(tNeg).single())
        val tNoDur = base(duration = null, values = mapOf(SettingKey.SEGMENT_MINUTES to "10"))
        assertSame(tNoDur, expandSegments(tNoDur).single())
    }

    @Test
    fun expands32MinutesIntoFourTasks() {
        val parts = expandSegments(
            base(values = mapOf(SettingKey.SEGMENT_MINUTES to "10"))
        )
        assertEquals(4, parts.size)
        assertEquals("/out/a_part1.mp4", parts[0].outputPath)
        assertEquals("/out/a_part2.mp4", parts[1].outputPath)
        assertEquals("/out/a_part4.mp4", parts[3].outputPath)
        // 边界：段 i = [i*600, (i+1)*600]，末段到 1920
        assertEquals("0:00", parts[0].settings.of(SettingKey.TRIM_START))
        assertEquals("10:00", parts[0].settings.of(SettingKey.TRIM_END))
        assertEquals("10:00", parts[1].settings.of(SettingKey.TRIM_START))
        assertEquals("20:00", parts[1].settings.of(SettingKey.TRIM_END))
        assertEquals("30:00", parts[3].settings.of(SettingKey.TRIM_START))
        assertEquals("32:00", parts[3].settings.of(SettingKey.TRIM_END))
        // 任务元信息保留
        assertEquals("mp4_h264", parts[1].presetId)
        assertEquals("a.avi", parts[1].inputName)
    }

    @Test
    fun segmentWithTrimSplitsTrimmedRange() {
        val parts = expandSegments(
            base(
                values = mapOf(
                    SettingKey.SEGMENT_MINUTES to "10",
                    SettingKey.TRIM_START to "5:00",
                    SettingKey.TRIM_END to "25:00",
                )
            )
        )
        assertEquals(2, parts.size)
        assertEquals("5:00", parts[0].settings.of(SettingKey.TRIM_START))
        assertEquals("15:00", parts[0].settings.of(SettingKey.TRIM_END))
        assertEquals("15:00", parts[1].settings.of(SettingKey.TRIM_START))
        assertEquals("25:00", parts[1].settings.of(SettingKey.TRIM_END))
    }

    @Test
    fun compressSplitsTargetVolumeEvenly() {
        val parts = expandSegments(
            base(
                presetId = FfmpegEngine.COMPRESS_PRESET_ID,
                duration = 1920.0,
                values = mapOf(
                    SettingKey.SEGMENT_MINUTES to "10",
                    SettingKey.TARGET_VOLUME_MB to "50",
                ),
            )
        )
        assertEquals(4, parts.size)
        // 50 = 12*4 + 2 → 前 2 段 13MB，后 2 段 12MB
        assertEquals("13", parts[0].settings.of(SettingKey.TARGET_VOLUME_MB))
        assertEquals("13", parts[1].settings.of(SettingKey.TARGET_VOLUME_MB))
        assertEquals("12", parts[2].settings.of(SettingKey.TARGET_VOLUME_MB))
        assertEquals("12", parts[3].settings.of(SettingKey.TARGET_VOLUME_MB))
    }

    @Test
    fun nonCompressDoesNotAddTargetVolume() {
        val parts = expandSegments(
            base(values = mapOf(SettingKey.SEGMENT_MINUTES to "16"))
        )
        assertEquals(2, parts.size)
        assertTrue(parts[0].settings.of(SettingKey.TARGET_VOLUME_MB).isEmpty())
    }

    @Test
    fun singleSegmentHasNoPartSuffix() {
        val t = base(duration = 300.0, values = mapOf(SettingKey.SEGMENT_MINUTES to "10"))
        val parts = expandSegments(t)
        assertEquals(1, parts.size)
        assertEquals("/out/a.mp4", parts.single().outputPath)
    }

    // ---------- ConvertTask.inputBytes ----------

    @Test
    fun inputBytesCarriedThroughCopy() {
        val t = base().copy(inputBytes = 123456)
        assertEquals(123456, t.inputBytes)
        // 未设置时为 null
        assertNull(base().inputBytes)
    }

    // ---------- resetForRetry（失败重试的状态还原） ----------

    @Test
    fun resetForRetryRestoresUnlockDestDir() {
        // 模拟"解密成功、搬运失败"后的任务：outputPath 已被改写成 .mp3 产物
        val t = ConvertTask(
            id = "u1",
            kind = MediaKind.AUDIO,
            inputPath = "/in/a.ncm",
            inputName = "a.ncm",
            presetId = "unlock_ncm",
            presetName = "NCM",
            settings = ConvertSettings.empty,
            outputPath = "/out/audio/a.mp3",
            createdAt = 0L,
            unlockFormat = "ncm",
            unlockDestDir = "/out/audio",
            status = TaskStatus.FAILED,
            progress = 1.0,
            error = "脱壳失败：xxx",
        )

        val r = resetForRetry(t)
        assertEquals(
            "必须还原成目录，否则原生端把文件路径当目录拼子路径",
            "/out/audio",
            r.outputPath,
        )
        assertEquals("/out/audio", r.unlockDestDir)
        assertEquals("ncm", r.unlockFormat)
        assertEquals(TaskStatus.QUEUED, r.status)
        assertEquals(0.0, r.progress, 0.0)
        assertNull(r.error)
    }

    @Test
    fun resetForRetryClearsStateForNormalTask() {
        val t = base().copy(
            status = TaskStatus.FAILED,
            progress = 0.4,
            error = "boom",
        )
        val r = resetForRetry(t)
        assertEquals("/out/a.mp4", r.outputPath)
        assertEquals(TaskStatus.QUEUED, r.status)
        assertEquals(0.0, r.progress, 0.0)
        assertNull(r.error)
    }

    // ---------- mergeUnlockResult（解密成功后的状态合并） ----------

    private fun unlockTask(status: TaskStatus): ConvertTask = ConvertTask(
        id = "u1",
        kind = MediaKind.AUDIO,
        inputPath = "/in/a.ncm",
        inputName = "a.ncm",
        presetId = "unlock_ncm",
        presetName = "NCM",
        settings = ConvertSettings.empty,
        outputPath = "/out/audio",
        createdAt = 0L,
        unlockFormat = "ncm",
        unlockDestDir = "/out/audio",
        status = status,
        progress = 0.5,
    )

    @Test
    fun mergeUnlockResultKeepsRunningStatus() {
        // 回归：旧实现拿入口快照整体覆盖 state，快照 status 是 queued，
        // 任务在"搬运到目标"的 await 窗口里看似重新排队，被二次拉起
        // 反复重跑（完成/进行中横跳 + CPU 反复解密发烫）
        val r = mergeUnlockResult(
            unlockTask(status = TaskStatus.RUNNING),
            "/out/audio/a.mp3",
        )
        assertEquals(
            "搬运完成前任务仍在进行，绝不能回到 queued 让队列重新拉起",
            TaskStatus.RUNNING,
            r.status,
        )
        assertEquals("/out/audio/a.mp3", r.outputPath)
        assertEquals(1.0, r.progress, 0.0)
    }

    @Test
    fun mergeUnlockResultWritesProductPathAndProgress() {
        val t = unlockTask(status = TaskStatus.RUNNING)
        val r = mergeUnlockResult(t, "/out/audio/b.flac")
        assertEquals(t.id, r.id)
        assertEquals(t.inputPath, r.inputPath)
        assertEquals(t.unlockFormat, r.unlockFormat)
        assertEquals(t.unlockDestDir, r.unlockDestDir)
        assertEquals("/out/audio/b.flac", r.outputPath)
    }

    // ---------- summary 不受新参数破坏 ----------

    @Test
    fun summaryIncludesTrimAndSegmentSettings() {
        val s = ConvertSettings(
            mapOf(
                SettingKey.TRIM_START to "0",
                SettingKey.SEGMENT_MINUTES to "10",
            )
        )
        assertTrue(s.summary.contains("10"))
    }
}
