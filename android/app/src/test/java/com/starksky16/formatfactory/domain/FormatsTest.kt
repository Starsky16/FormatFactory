package com.starksky16.formatfactory.domain

import com.starksky16.formatfactory.ui.kAudioExtensions
import com.starksky16.formatfactory.ui.kAudioInputExtensions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/// 转码补强的命令拼装测试（T8 视频→音频 / T9 仅换容器 / T10 自定义 MP4 faststart）。
/// 只断言"拼出来的命令"，不跑真实 FFmpeg。
class FormatsTest {

    private fun taskFor(
        kind: MediaKind,
        presetId: String,
        settings: ConvertSettings,
        inputPath: String = "/tmp/in.mp4",
    ): ConvertTask = ConvertTask(
        id = "t1",
        kind = kind,
        inputPath = inputPath,
        inputName = "in.mp4",
        presetId = presetId,
        presetName = presetId,
        settings = settings,
        outputPath = "/tmp/out.bin",
        createdAt = 0L,
    )

    /// 取某个预设的"界面初始值"，再按需覆盖个别参数。
    private fun settingsOf(
        preset: FormatPreset,
        overrides: Map<SettingKey, String> = emptyMap(),
    ): ConvertSettings = ConvertSettings(
        preset.fields.associate { it.key to it.initialValue } + overrides
    )

    private fun commandFor(
        kind: MediaKind,
        presetId: String,
        overrides: Map<SettingKey, String> = emptyMap(),
        inputPath: String = "/tmp/in.mp4",
        outputPath: String = "/tmp/out.bin",
        inputHasAttachedPic: Boolean = false,
    ): String {
        val preset = presetById(kind, presetId)!!
        val task = taskFor(kind, presetId, settingsOf(preset, overrides), inputPath)
        return FfmpegEngine.buildCommand(
            task.copy(
                outputPath = outputPath,
                inputHasAttachedPic = inputHasAttachedPic,
            )
        )
    }

    // ---------- T8 视频 → 音频（只提取音轨） ----------

    @Test
    fun audioInputIncludesVideoExtensions() {
        assertTrue(kAudioInputExtensions.containsAll(kAudioExtensions))
        assertTrue(kAudioInputExtensions.containsAll(listOf("mp4", "mkv", "mov", "webm")))
    }

    @Test
    fun everyAudioPresetHasVn() {
        for (preset in presetsFor(MediaKind.AUDIO)) {
            val cmd = commandFor(MediaKind.AUDIO, preset.id)
            assertTrue("${preset.id} 缺少 -vn", cmd.contains("-vn"))
        }
    }

    @Test
    fun pureAudioInputStillHasVn() {
        val cmd = commandFor(MediaKind.AUDIO, "audio_mp3", inputPath = "/tmp/in.flac")
        assertTrue(cmd.contains("-vn"))
        assertTrue(cmd.contains("-i \"/tmp/in.flac\""))
    }

    // ---------- T9 仅换容器（remux，不重新编码） ----------

    @Test
    fun remuxPresetOrderedBeforeCustom() {
        val ids = presetsFor(MediaKind.VIDEO).map { it.id }
        assertTrue(ids.contains("video_remux"))
        assertTrue(ids.indexOf("video_remux") < ids.indexOf("video_custom"))
    }

    @Test
    fun remuxMp4HasCopyAndFaststart() {
        val cmd = commandFor(
            MediaKind.VIDEO,
            "video_remux",
            overrides = mapOf(SettingKey.CONTAINER to "MP4"),
        )
        assertTrue(cmd.contains("-c copy"))
        assertTrue(cmd.contains("-map 0:v?"))
        assertTrue(cmd.contains("-map 0:a?"))
        assertTrue(cmd.contains("+faststart"))
        assertFalse(cmd.contains("libx264"))
    }

    @Test
    fun remuxMkvHasNoFaststart() {
        val cmd = commandFor(
            MediaKind.VIDEO,
            "video_remux",
            overrides = mapOf(SettingKey.CONTAINER to "MKV"),
        )
        assertTrue(cmd.contains("-c copy"))
        assertFalse(cmd.contains("faststart"))
        assertTrue(cmd.endsWith("\"/tmp/out.bin\""))
    }

    @Test
    fun remuxExtFollowsContainer() {
        val preset = presetById(MediaKind.VIDEO, "video_remux")!!
        assertEquals(
            "mkv",
            preset.outExt(settingsOf(preset, overrides = mapOf(SettingKey.CONTAINER to "MKV"))),
        )
        assertEquals(
            "webm",
            preset.outExt(settingsOf(preset, overrides = mapOf(SettingKey.CONTAINER to "WebM"))),
        )
    }

    // ---------- T10 自定义视频：MP4/MOV 补 +faststart ----------

    @Test
    fun customMp4HasFaststart() {
        val cmd = commandFor(MediaKind.VIDEO, "video_custom")
        assertTrue(cmd.contains("+faststart"))
    }

    @Test
    fun customMovHasFaststart() {
        val cmd = commandFor(
            MediaKind.VIDEO,
            "video_custom",
            overrides = mapOf(SettingKey.CONTAINER to "MOV"),
        )
        assertTrue(cmd.contains("+faststart"))
    }

    @Test
    fun customNonMovHasNoFaststart() {
        for (container in listOf("MKV", "WebM", "AVI", "FLV", "3GP")) {
            val cmd = commandFor(
                MediaKind.VIDEO,
                "video_custom",
                overrides = mapOf(SettingKey.CONTAINER to container),
            )
            assertFalse("$container 不该出现 faststart", cmd.contains("faststart"))
        }
    }

    @Test
    fun builtInMp4FaststartUnchanged() {
        assertTrue(commandFor(MediaKind.VIDEO, "mp4_h264").contains("+faststart"))
        assertFalse(commandFor(MediaKind.VIDEO, "mkv_hevc").contains("faststart"))
    }

    // ---------- isMovContainer ----------

    @Test
    fun isMovContainerOnlyMp4AndMov() {
        val mov = ConvertSettings(mapOf(SettingKey.CONTAINER to "MOV"))
        val mp4 = ConvertSettings(mapOf(SettingKey.CONTAINER to "MP4"))
        val mkv = ConvertSettings(mapOf(SettingKey.CONTAINER to "MKV"))
        assertTrue(isMovContainer(mov))
        assertTrue(isMovContainer(mp4))
        assertFalse(isMovContainer(mkv))
    }

    // ---------- §12 标签显式保留 ----------

    @Test
    fun videoTaskHasMapMetadata() {
        assertTrue(commandFor(MediaKind.VIDEO, "mp4_h264").contains("-map_metadata 0"))
    }

    @Test
    fun audioTaskHasMapMetadata() {
        assertTrue(commandFor(MediaKind.AUDIO, "audio_mp3").contains("-map_metadata 0"))
    }

    @Test
    fun biliMergeHasMapMetadata() {
        val cmd = FfmpegEngine.buildCommand(
            ConvertTask(
                id = "t2",
                kind = MediaKind.VIDEO,
                inputPath = "/tmp/video.m4s",
                inputName = "video.m4s",
                presetId = BiliCache.COPY_PRESET_ID,
                presetName = "B站合并",
                settings = ConvertSettings.empty,
                outputPath = "/tmp/out.mp4",
                mergeAudioPath = "/tmp/audio.m4s",
                createdAt = 0L,
            )
        )
        assertTrue(cmd.contains("-map_metadata 0"))
        assertTrue(cmd.contains("-c copy"))
    }

    // ---------- §12 封面保留（音频输出映射 attached_pic） ----------

    @Test
    fun attachedPicAudioToM4aMapsCover() {
        val cmd = commandFor(
            MediaKind.AUDIO,
            "audio_m4a",
            inputPath = "/tmp/in.mp3",
            outputPath = "/tmp/out.m4a",
            inputHasAttachedPic = true,
        )
        assertFalse("-vn 会把封面一起丢掉", cmd.contains("-vn"))
        assertTrue(cmd.contains("-map 0:a:0"))
        assertTrue(cmd.contains("-map 0:v:0"))
        assertTrue(cmd.contains("-c:v copy"))
        assertTrue(cmd.contains("-disposition:v:0 attached_pic"))
    }

    @Test
    fun attachedPicAudioToMp3AndFlacMapsCover() {
        for ((presetId, outputPath) in mapOf(
            "audio_mp3" to "/tmp/out.mp3",
            "audio_flac" to "/tmp/out.flac",
        )) {
            val cmd = commandFor(
                MediaKind.AUDIO,
                presetId,
                inputPath = "/tmp/in.mp3",
                outputPath = outputPath,
                inputHasAttachedPic = true,
            )
            assertFalse(presetId, cmd.contains("-vn"))
            assertTrue(presetId, cmd.contains("attached_pic"))
        }
    }

    @Test
    fun wavKeepsVnNoCoverMapping() {
        val cmd = commandFor(
            MediaKind.AUDIO,
            "audio_wav",
            inputPath = "/tmp/in.mp3",
            outputPath = "/tmp/out.wav",
            inputHasAttachedPic = true,
        )
        assertTrue(cmd.contains("-vn"))
        assertFalse(cmd.contains("attached_pic"))
    }

    @Test
    fun oggAndOpusDoNotMapCover() {
        for ((presetId, outputPath) in mapOf(
            "audio_ogg" to "/tmp/out.ogg",
            "audio_opus" to "/tmp/out.opus",
        )) {
            val cmd = commandFor(
                MediaKind.AUDIO,
                presetId,
                inputPath = "/tmp/in.mp3",
                outputPath = outputPath,
                inputHasAttachedPic = true,
            )
            assertTrue(presetId, cmd.contains("-vn"))
            assertFalse(presetId, cmd.contains("attached_pic"))
        }
    }

    @Test
    fun audioWithoutCoverKeepsVn() {
        val cmd = commandFor(
            MediaKind.AUDIO,
            "audio_m4a",
            inputPath = "/tmp/in.mp3",
            outputPath = "/tmp/out.m4a",
        )
        assertTrue(cmd.contains("-vn"))
        assertFalse(cmd.contains("attached_pic"))
    }

    @Test
    fun videoTaskIgnoresCoverMapping() {
        val cmd = commandFor(
            MediaKind.VIDEO,
            "mp4_h264",
            inputPath = "/tmp/in.mp3",
            outputPath = "/tmp/out.mp4",
            inputHasAttachedPic = true,
        )
        assertFalse(cmd.contains("attached_pic"))
    }

    // ---------- §12 JPG 直通保 EXIF（未改尺寸/质量时流复制） ----------

    @Test
    fun jpgToJpgDefaultPassthrough() {
        val cmd = commandFor(
            MediaKind.IMAGE,
            "img_jpg",
            inputPath = "/tmp/in.jpg",
            outputPath = "/tmp/out.jpg",
        )
        assertTrue(cmd.contains("-c:v copy"))
        assertFalse(cmd.contains("mjpeg"))
    }

    @Test
    fun jpgQualityChangeReencodes() {
        val cmd = commandFor(
            MediaKind.IMAGE,
            "img_jpg",
            inputPath = "/tmp/in.jpg",
            outputPath = "/tmp/out.jpg",
            overrides = mapOf(SettingKey.IMAGE_QUALITY to "60"),
        )
        assertTrue(cmd.contains("mjpeg"))
        assertFalse(cmd.contains("-c:v copy"))
    }

    @Test
    fun jpgResolutionChangeReencodes() {
        val cmd = commandFor(
            MediaKind.IMAGE,
            "img_jpg",
            inputPath = "/tmp/in.jpg",
            outputPath = "/tmp/out.jpg",
            overrides = mapOf(SettingKey.RESOLUTION to "1280 宽"),
        )
        assertTrue(cmd.contains("mjpeg"))
    }

    @Test
    fun jpgToPngNotPassthrough() {
        val cmd = commandFor(
            MediaKind.IMAGE,
            "img_png",
            inputPath = "/tmp/in.jpg",
            outputPath = "/tmp/out.png",
        )
        assertTrue(cmd.contains("-c:v png"))
    }

    @Test
    fun jpgToJpgNonDefaultQualityReencodes() {
        val cmd = commandFor(
            MediaKind.IMAGE,
            "img_custom",
            inputPath = "/tmp/in.jpg",
            outputPath = "/tmp/out.jpg",
            overrides = mapOf(
                SettingKey.CONTAINER to "JPG",
                SettingKey.IMAGE_QUALITY to "90",
            ),
        )
        assertTrue(cmd.contains("mjpeg"))
    }
}
