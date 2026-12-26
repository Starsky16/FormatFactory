package com.starksky16.formatfactory.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

/// FFmpeg 引擎的裁剪注入与压缩命令拼装测试。
/// 重点：-ss 必须位于 -i 之前（输入级 seek）、remux+裁剪组合、
/// 两遍编码命令的码率/maxrate/bufsize 与音频降档。
class FfmpegEngineTest {

    private fun task(
        presetId: String = "mp4_h264",
        values: Map<SettingKey, String> = emptyMap(),
        duration: Double? = 1920.0,
    ): ConvertTask = ConvertTask(
        id = "t1",
        kind = MediaKind.VIDEO,
        inputPath = "/in/a.avi",
        inputName = "a.avi",
        presetId = presetId,
        presetName = presetId,
        settings = ConvertSettings(values),
        outputPath = "/out/a.mp4",
        createdAt = 0L,
        inputDurationSeconds = duration,
    )

    // ---------- 裁剪注入（普通预设） ----------

    @Test
    fun trimInjection_ssBeforeInputAndTIsDuration() {
        val cmd = FfmpegEngine.buildCommand(
            task(values = mapOf(SettingKey.TRIM_START to "10", SettingKey.TRIM_END to "70"))
        )
        assertTrue(cmd.contains("-ss 10"))
        assertTrue(cmd.indexOf("-ss 10") < cmd.indexOf("-i "))
        assertTrue(cmd.contains("-t 60"))
    }

    @Test
    fun trimInjection_remuxKeepsCopy() {
        val cmd = FfmpegEngine.buildCommand(
            task(
                presetId = "video_remux",
                values = mapOf(SettingKey.TRIM_START to "1:00", SettingKey.TRIM_END to "2:00"),
            )
        )
        assertTrue(cmd.contains("-c copy"))
        assertTrue(cmd.contains("-ss 60"))
        assertTrue(cmd.indexOf("-ss 60") < cmd.indexOf("-i "))
        assertTrue(cmd.contains("-t 60"))
    }

    @Test
    fun trimInjection_onlyStart() {
        val cmd = FfmpegEngine.buildCommand(
            task(values = mapOf(SettingKey.TRIM_START to "5:00"))
        )
        assertTrue(cmd.contains("-ss 300"))
        assertTrue(cmd.contains("-t 1620"))
    }

    @Test
    fun trimInjection_onlyEndWithoutDuration() {
        val cmd = FfmpegEngine.buildCommand(
            task(duration = null, values = mapOf(SettingKey.TRIM_END to "30"))
        )
        assertTrue(cmd.contains("-t 30"))
    }

    @Test
    fun trimInjection_outOfRangeOrReversedInjectsNothing() {
        val cmd = FfmpegEngine.buildCommand(
            task(values = mapOf(SettingKey.TRIM_START to "99:00", SettingKey.TRIM_END to "100:00"))
        )
        assertFalse(cmd.contains("-ss "))
        assertFalse(cmd.contains("-t "))
    }

    @Test
    fun trimInjection_endClampedToSource() {
        val cmd = FfmpegEngine.buildCommand(
            task(values = mapOf(SettingKey.TRIM_END to "99:00"))
        )
        // 99:00 超过源 32 分钟 → 覆盖全程，不加参数
        assertFalse(cmd.contains("-t "))
        assertFalse(cmd.contains("-ss "))
    }

    // ---------- 压缩命令（两遍编码） ----------

    private fun compressValues(
        targetMB: String = "50",
        resolutionCap: String? = null,
        fpsCap: String? = null,
    ): Map<SettingKey, String> = buildMap {
        put(SettingKey.TARGET_VOLUME_MB, targetMB)
        if (resolutionCap != null) put(SettingKey.RESOLUTION_CAP, resolutionCap)
        if (fpsCap != null) put(SettingKey.FPS_CAP, fpsCap)
    }

    @Test
    fun compressCommand_pass1Analyze() {
        val cmd = FfmpegEngine.buildCompressCommand(
            task(
                presetId = FfmpegEngine.COMPRESS_PRESET_ID,
                duration = 300.0,
                values = compressValues(),
            ),
            pass = 1,
        )
        assertTrue(cmd.contains("-i \"/in/a.avi\""))
        assertTrue(cmd.contains("-b:v 1242k"))
        assertTrue(cmd.contains("-pass 1"))
        assertTrue(cmd.contains("-passlogfile"))
        assertTrue(cmd.contains("-an"))
        assertTrue(cmd.contains("-f null"))
        assertTrue(cmd.endsWith("\"/dev/null\""))
        // pass1 不产出正片：没有音频编码与输出文件
        assertFalse(cmd.contains("-b:a"))
        assertFalse(cmd.contains("\"/out/a.mp4\""))
    }

    @Test
    fun compressCommand_pass2Encode() {
        val cmd = FfmpegEngine.buildCompressCommand(
            task(
                presetId = FfmpegEngine.COMPRESS_PRESET_ID,
                duration = 300.0,
                values = compressValues(),
            ),
            pass = 2,
        )
        assertTrue(cmd.contains("-i \"/in/a.avi\""))
        assertTrue(cmd.contains("-b:v 1242k"))
        assertTrue(cmd.contains("-maxrate 1863k")) // 1242 * 1.5
        assertTrue(cmd.contains("-bufsize 1863k"))
        assertTrue(cmd.contains("-pass 2"))
        assertTrue(cmd.contains("-c:a aac"))
        assertTrue(cmd.contains("-b:a 128k"))
        assertTrue(cmd.contains("-movflags +faststart"))
        assertTrue(cmd.endsWith("\"/out/a.mp4\""))
    }

    @Test
    fun compressCommand_audioDropsTo64k() {
        // 250 kbps 总码率场景 → 视频码率 181（<300）→ 音频降 64k
        val cmd = FfmpegEngine.buildCompressCommand(
            task(
                presetId = FfmpegEngine.COMPRESS_PRESET_ID,
                duration = 100.0,
                values = compressValues(targetMB = "3"), // 3 MiB @100s ≈ 251 kbps
            ),
            pass = 2,
        )
        assertTrue(cmd.contains("-b:a 64k"))
    }

    @Test
    fun compressCommand_capsInjected() {
        val cmd = FfmpegEngine.buildCompressCommand(
            task(
                presetId = FfmpegEngine.COMPRESS_PRESET_ID,
                duration = 300.0,
                values = compressValues(resolutionCap = "720p", fpsCap = "30"),
            ),
            pass = 2,
        )
        assertTrue(cmd.contains("scale=-2:min(ih\\,720)"))
        assertTrue(cmd.contains("-r 30"))
    }

    @Test
    fun compressCommand_bitrateUsesTrimmedDuration() {
        // 50 MiB / 50s（裁剪后） → 总码率 8388.6*0.98-128 ≈ 8093
        val cmd = FfmpegEngine.buildCompressCommand(
            task(
                presetId = FfmpegEngine.COMPRESS_PRESET_ID,
                duration = 300.0,
                values = compressValues() + mapOf(
                    SettingKey.TRIM_START to "10",
                    SettingKey.TRIM_END to "60",
                ),
            ),
            pass = 2,
        )
        val kbps = ((50.0 * 1024 * 1024 * 8 / 50 / 1000 * 0.98) - 128).roundToInt()
        assertTrue(cmd.contains("-b:v ${kbps}k"))
        assertTrue(cmd.contains("-ss 10"))
        assertTrue(cmd.contains("-t 50"))
    }

    // ---------- 硬件加速压缩命令（MediaCodec 单遍） ----------

    private fun hwValues(targetMB: String = "50"): Map<SettingKey, String> =
        mapOf(SettingKey.TARGET_VOLUME_MB to targetMB)

    @Test
    fun hardwareCommand_mediaCodecSinglePass() {
        val cmd = FfmpegEngine.buildHardwareCompressCommand(
            task(
                presetId = FfmpegEngine.COMPRESS_PRESET_ID,
                duration = 300.0,
                values = hwValues(),
            )
        )
        assertTrue(cmd.contains("-c:v h264_mediacodec"))
        assertTrue(cmd.contains("-b:v 1242k"))
        assertTrue(cmd.contains("-maxrate 1863k"))
        assertTrue(cmd.contains("-bufsize 1863k"))
        // MediaCodec 不支持两遍编码与 -preset
        assertFalse(cmd.contains("-pass"))
        assertFalse(cmd.contains("-passlogfile"))
        assertFalse(cmd.contains("-preset"))
        assertTrue(cmd.contains("-pix_fmt nv12")) // MediaCodec 偏好的输入格式
        assertTrue(cmd.contains("-c:a aac"))
        assertTrue(cmd.contains("-b:a 128k"))
        assertTrue(cmd.contains("-movflags +faststart"))
        assertTrue(cmd.endsWith("\"/out/a.mp4\""))
    }

    @Test
    fun hardwareCommand_capsAndTrimInjected() {
        val cmd = FfmpegEngine.buildHardwareCompressCommand(
            task(
                presetId = FfmpegEngine.COMPRESS_PRESET_ID,
                duration = 300.0,
                values = hwValues() + mapOf(
                    SettingKey.TRIM_START to "10",
                    SettingKey.TRIM_END to "70",
                    SettingKey.RESOLUTION_CAP to "720p",
                    SettingKey.FPS_CAP to "30",
                ),
            )
        )
        assertTrue(cmd.contains("-ss 10"))
        assertTrue(cmd.contains("-t 60"))
        assertTrue(cmd.contains("scale=-2:min(ih\\,720)"))
        assertTrue(cmd.contains("-r 30"))
    }

    // ---------- buildCommand 路由 ----------

    @Test
    fun buildCommand_routesCompressToPass2() {
        val cmd = FfmpegEngine.buildCommand(
            task(
                presetId = FfmpegEngine.COMPRESS_PRESET_ID,
                duration = 300.0,
                values = mapOf(SettingKey.TARGET_VOLUME_MB to "50"),
            )
        )
        assertTrue(cmd.contains("-pass 2"))
        assertTrue(cmd.endsWith("\"/out/a.mp4\""))
    }
}
