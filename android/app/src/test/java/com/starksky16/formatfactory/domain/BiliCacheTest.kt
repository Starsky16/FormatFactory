package com.starksky16.formatfactory.domain

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/// B站缓存解析 + 合并命令拼装的单元测试。
/// 用临时目录搭出真实缓存结构（entry.json + 清晰度目录 + video.m4s/audio.m4s）。
class BiliCacheTest {

    private lateinit var root: File

    @Before
    fun setUp() {
        root = Files.createTempDirectory("bili_cache_test").toFile()
    }

    @After
    fun tearDown() {
        if (root.exists()) root.deleteRecursively()
    }

    private fun writeFile(relative: String, content: String = "data") {
        val f = File(root, relative)
        f.parentFile?.mkdirs()
        f.writeText(content)
    }

    private fun writeEntry(relativeDir: String, json: String) =
        writeFile("$relativeDir/entry.json", json)

    private fun entryJson(
        title: String = "测试视频",
        part: String = "第一讲",
        page: Int = 1,
        ms: Int = 2448921,
        quality: String = "360P",
        completed: Boolean = true,
    ): String =
        """{"title":"$title","is_completed":$completed,"total_time_milli":$ms,""" +
            """"quality_pithy_description":"$quality","page_data":{"part":"$part",""" +
            """"page":$page,"download_title":"$title"}}"""

    @Test
    fun standardDashCacheReadsTitleAndStreams() {
        writeEntry("114087971265806/c_25763846981", entryJson())
        writeFile("114087971265806/c_25763846981/cover.jpg")
        writeFile("114087971265806/c_25763846981/16/index.json", "{}")
        writeFile("114087971265806/c_25763846981/16/video.m4s", "0123456789")
        writeFile("114087971265806/c_25763846981/16/audio.m4s", "01234")

        val items = BiliCache.scan(root.path)

        assertEquals(1, items.size)
        val item = items.single()
        assertEquals("测试视频", item.title)
        assertTrue(item.hasVideo)
        assertEquals("360P", item.qualityTag)
        assertTrue(item.complete)
        assertEquals(2448.921, item.durationSeconds!!, 0.001)
        assertTrue(item.videoPath.endsWith("16${File.separator}video.m4s"))
        assertNotNull(item.audioPath)
        assertTrue(item.audioPath!!.endsWith("16${File.separator}audio.m4s"))
        assertEquals(15L, item.sizeBytes)
    }

    @Test
    fun multipleQualitiesKeepHighest() {
        writeEntry("104001/c_1", entryJson(title = "多清晰度"))
        for (q in listOf("16", "32", "80")) {
            writeFile("104001/c_1/$q/video.m4s", "v")
            writeFile("104001/c_1/$q/audio.m4s", "a")
        }
        val items = BiliCache.scan(root.path)
        assertEquals(1, items.size)
        assertTrue(items.single().videoPath.endsWith("80${File.separator}video.m4s"))
    }

    @Test
    fun legacyBlvNamingRecognized() {
        writeEntry("999", entryJson(title = "老缓存", quality = ""))
        writeFile("999/0.blv", "v")
        writeFile("999/1.blv", "a")
        val item = BiliCache.scan(root.path).single()
        assertTrue(item.hasVideo)
        assertTrue(item.videoPath.endsWith("0.blv"))
        assertNotNull(item.audioPath)
        assertTrue(item.audioPath!!.endsWith("1.blv"))
        assertEquals("999", item.qualityTag) // 条目里没有清晰度 → 退回清晰度目录名
    }

    @Test
    fun epStructureReadsEpisodeTitle() {
        // 番剧没有 page_data，分集信息在 ep{index_title, index} 里
        writeEntry(
            "104001",
            """{"title":"某番剧","type_tag":"番剧","is_completed":true,""" +
                """"total_time_milli":1440000,"ep":{"index_title":"第1话 出发","index":1}}""",
        )
        writeFile("104001/16/video.m4s", "0123456789")
        writeFile("104001/16/audio.m4s", "01234")

        val item = BiliCache.scan(root.path).single()

        // 集号是 1（不是多分P），但番剧必须把分集名带出来，否则多集重名
        assertEquals("某番剧 - 第1话 出发", item.title)
        assertEquals(1440.0, item.durationSeconds!!, 0.001)
        assertTrue(item.hasVideo)
        assertNotNull(item.audioPath)
    }

    @Test
    fun epInheritedFromOuterEntry() {
        writeEntry(
            "104002",
            """{"title":"某番剧 第二季","ep":{"index_title":"第3话 重逢","index":3}}""",
        )
        // 清晰度层的 entry.json 通常只有清晰度/完成度，没有 ep
        writeEntry(
            "104002/c_1",
            """{"is_completed":false,"total_time_milli":600000,""" +
                """"quality_pithy_description":"1080P"}""",
        )
        writeFile("104002/c_1/80/video.m4s", "v")
        writeFile("104002/c_1/80/audio.m4s", "a")

        val item = BiliCache.scan(root.path).single()

        assertEquals("某番剧 第二季 - 第3话 重逢", item.title)
        assertEquals("1080P", item.qualityTag)
        assertFalse(item.complete)
    }

    @Test
    fun singlePageUsesTitleOnly() {
        writeEntry("100/c_1", entryJson(title = "普通视频", part = "分P名", page = 1))
        writeFile("100/c_1/16/video.m4s", "v")
        writeFile("100/c_1/16/audio.m4s", "a")

        // page=1 且非番剧 → 不带后缀（避免与视频标题重复）
        assertEquals("普通视频", BiliCache.scan(root.path).single().title)
    }

    @Test
    fun audioOnlyCacheHasNoVideo() {
        writeEntry("100/c_1", entryJson(title = "纯音频"))
        writeFile("100/c_1/16/audio.m4s", "a")
        val item = BiliCache.scan(root.path).single()
        assertFalse(item.hasVideo)
        assertNull(item.audioPath)
        assertTrue(item.videoPath.endsWith("audio.m4s"))
    }

    @Test
    fun multiPageIncludesPartName() {
        writeEntry("200/c_2", entryJson(title = "合集", part = "第二讲", page = 2))
        writeFile("200/c_2/32/video.m4s", "v")
        writeFile("200/c_2/32/audio.m4s", "a")
        assertEquals("合集 - P2 第二讲", BiliCache.scan(root.path).single().title)
    }

    @Test
    fun incompleteCacheFlagged() {
        writeEntry("300/c_3", entryJson(title = "没下完", completed = false))
        writeFile("300/c_3/16/video.m4s", "v")
        writeFile("300/c_3/16/audio.m4s", "a")
        assertFalse(BiliCache.scan(root.path).single().complete)
    }

    @Test
    fun nonCacheDirReturnsEmpty() {
        writeFile("empty/readme.txt")
        assertTrue(BiliCache.scan(root.path).isEmpty())
    }

    @Test
    fun durationAsStringParsed() {
        writeEntry(
            "100/c_str",
            """{"title":"字符串时长","is_completed":true,"total_time_milli":"2448921",""" +
                """"quality_pithy_description":"720P","page_data":{"part":"第一讲",""" +
                """"page":1,"download_title":"字符串时长"}}""",
        )
        writeFile("100/c_str/16/video.m4s", "v")
        writeFile("100/c_str/16/audio.m4s", "a")
        assertEquals(2448.921, BiliCache.scan(root.path).single().durationSeconds!!, 0.001)
    }

    @Test
    fun safeFileNameSanitizesAndTruncates() {
        assertEquals("a_b_c_d_e_f_g_h_i", BiliCache.safeFileName("a/b:c*d?e\"f<g>h|i"))
        assertEquals("bili_video", BiliCache.safeFileName("   "))
        val long = "x".repeat(200)
        assertEquals(60, BiliCache.safeFileName(long).length)
    }

    private fun copyTask(audioPath: String? = null): ConvertTask = ConvertTask(
        id = "t1",
        kind = MediaKind.VIDEO,
        inputPath = "/cache/16/video.m4s",
        inputName = "视频.mp4",
        presetId = BiliCache.COPY_PRESET_ID,
        presetName = "MP4（缓存合并）",
        settings = ConvertSettings.empty,
        outputPath = "/out/视频.mp4",
        createdAt = 0L,
        mergeAudioPath = audioPath,
    )

    @Test
    fun mergeCommandTwoInputsCopy() {
        val cmd = FfmpegEngine.buildCommand(copyTask(audioPath = "/cache/16/audio.m4s"))
        assertTrue(cmd.contains("-i \"/cache/16/video.m4s\""))
        assertTrue(cmd.contains("-i \"/cache/16/audio.m4s\""))
        assertTrue(cmd.contains("-map 0:v:0"))
        assertTrue(cmd.contains("-map 1:a:0"))
        assertTrue(cmd.contains("-c copy"))
        assertTrue(cmd.endsWith("\"/out/视频.mp4\""))
    }

    @Test
    fun singleInputHasNoStreamMap() {
        val cmd = FfmpegEngine.buildCommand(copyTask())
        assertTrue(cmd.contains("-i \"/cache/16/video.m4s\""))
        // 注意：-map_metadata 0 是标签映射不是流选择，允许出现
        assertFalse(cmd.contains("-map "))
        assertTrue(cmd.contains("-c copy"))
    }

    @Test
    fun normalPresetUnaffectedByBiliLogic() {
        val task = ConvertTask(
            id = "t2",
            kind = MediaKind.VIDEO,
            inputPath = "/in/a.avi",
            inputName = "a.avi",
            presetId = "mp4_h264",
            presetName = "MP4 (H.264)",
            settings = ConvertSettings(mapOf(SettingKey.VIDEO_QUALITY to "23")),
            outputPath = "/out/a.mp4",
            createdAt = 0L,
        )
        val cmd = FfmpegEngine.buildCommand(task)
        assertTrue(cmd.contains("\"/in/a.avi\""))
        assertFalse(cmd.contains("-map 0:v:0"))
        assertFalse(cmd.contains("-c copy"))
    }
}
