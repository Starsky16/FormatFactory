package com.starksky16.formatfactory.data

import com.starksky16.formatfactory.domain.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/// 原 test/file_store_test.dart 的 JVM 平移。
///
/// 平移说明：
///  - 纯逻辑部分（目录口径、Android 10 直写判定、命名去重、可写性探针、
///    publicDirIn、OutputPlan.needsExport）通过 FileStore.kt 中抽出的
///    Context 无关辅助函数验证，与原用例一一对应。
///  - **未平移（需 Android Context / Robolectric，JVM 单测无法构造 FileStore）**：
///    resolve / plan / appOutputDir / workDir / workspaceRoot / clearWorkspace /
///    publicDir / publicDirText / appOutputDirText / primaryExternalRoot / fileBytes
///    等实例方法的直接调用；它们的内部逻辑依赖 context.getExternalFilesDir / filesDir，
///    在此仓库没有 Robolectric 依赖的前提下不强行测试。
class FileStoreTest {

    private fun tempDir(prefix: String): File =
        File.createTempFile(prefix, "").apply {
            delete()
            mkdirs()
        }

    // ---------- 默认输出目录口径 ----------

    @Test
    fun allKindsLandUnderDownloadFormatExport() {
        assertEquals("FormatExport", FileStore.publicDirName)
        assertEquals(
            "Download/FormatExport/video",
            mediaStoreDirForKind(MediaKind.VIDEO),
        )
        assertEquals(
            "Download/FormatExport/audio",
            mediaStoreDirForKind(MediaKind.AUDIO),
        )
        assertEquals(
            "Download/FormatExport/image",
            mediaStoreDirForKind(MediaKind.IMAGE),
        )
    }

    @Test
    fun mediaStoreDirMatchesMediaKindDirName() {
        for (kind in MediaKind.entries) {
            assertTrue(mediaStoreDirForKind(kind).endsWith("/${kind.dirName}"))
        }
    }

    // ---------- 默认目录直写判定（Android 10 是权限死角） ----------

    @Test
    fun onlyApi29SkipsDirectWrite() {
        assertTrue(
            "WRITE_EXTERNAL_STORAGE 到 28 为止、MANAGE 到 30 起，29 两头落空",
            isPublicWriteBlockedSdk(29),
        )
        for (sdk in listOf(24, 28, 30, 33, 34, 35)) {
            assertFalse(isPublicWriteBlockedSdk(sdk))
        }
    }

    // ---------- 输出文件名（原名优先，重名加序号） ----------

    @Test
    fun keepsOriginalNameOnlyChangesExtension() {
        val dir = tempDir("ff_naming")
        try {
            val path = pathInDir(dir, "我的视频.mp4", "mp3")
            assertEquals(File(dir, "我的视频.mp3").path, path)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun appendsSequenceWhenNameTaken() {
        val dir = tempDir("ff_naming")
        try {
            File(dir, "song.mp3").writeText("x")
            val path = pathInDir(dir, "song.flac", "mp3")
            assertEquals(File(dir, "song_2.mp3").path, path)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun countsUpUntilFreeSequence() {
        val dir = tempDir("ff_naming")
        try {
            for (name in listOf("song.mp3", "song_2.mp3")) {
                File(dir, name).writeText("x")
            }
            val path = pathInDir(dir, "song.flac", "mp3")
            assertEquals(File(dir, "song_3.mp3").path, path)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun claimedPathsTreatedAsTakenAndBackfilled() {
        val dir = tempDir("ff_naming")
        try {
            val claimed = mutableSetOf<String>()
            val first = pathInDir(dir, "song.flac", "mp3", claimed)
            val second = pathInDir(dir, "song.flac", "mp3", claimed)
            assertEquals(File(dir, "song.mp3").path, first)
            assertEquals(File(dir, "song_2.mp3").path, second)
            assertTrue(claimed.containsAll(listOf(first, second)))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun inputWithoutExtensionStillGetsFallback() {
        val dir = tempDir("ff_naming")
        try {
            val path = pathInDir(dir, "noext", "mp4")
            assertEquals(File(dir, "noext.mp4").path, path)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------- ensureWritable（自选目录可写性探针） ----------

    @Test
    fun probeFileNameMustLookLikeRealMediaAndNotBeHidden() {
        assertTrue(FileStore.probeFileName.endsWith(".mp3"))
        assertFalse(
            "隐藏点文件在 Android 10 的 FUSE 上会被误判成可写",
            FileStore.probeFileName.startsWith("."),
        )
    }

    @Test
    fun writableDirReturnsTrueAndLeavesNoProbe() {
        val dir = tempDir("ff_writable")
        try {
            assertTrue(ensureWritableDir(dir, mutableSetOf()))
            val leftovers = dir.listFiles()
                ?.filter { it.path.contains(FileStore.probeFileName) }
                .orEmpty()
            assertTrue("探针文件必须自行删掉", leftovers.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun createsMissingDirectoriesBeforeWriting() {
        val base = tempDir("ff_writable")
        try {
            val sub = File(base, "a/b")
            assertTrue(ensureWritableDir(sub, mutableSetOf()))
            assertTrue(sub.exists())
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun returnsFalseWhenPathBlockedByFile() {
        val base = tempDir("ff_writable")
        try {
            val blocker = File(base, "blocker")
            blocker.writeText("x")
            assertFalse(ensureWritableDir(File(blocker.path), mutableSetOf()))
        } finally {
            base.deleteRecursively()
        }
    }

    // ---------- publicDirIn（默认目录必须先实测可写） ----------

    @Test
    fun publicDirInCreatesMissingDirectory() {
        val root = tempDir("ff_pub_root")
        try {
            val dir = File(root, "Download/FormatExport/${MediaKind.AUDIO.dirName}")
            dir.delete()
            val r = publicDirInRoot(root, MediaKind.AUDIO, mutableSetOf())
            assertEquals(dir.path, r?.path)
            assertTrue(dir.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun publicDirInReturnsExistingWritableDirectory() {
        val root = tempDir("ff_pub_root")
        try {
            val dir = File(root, "Download/FormatExport/${MediaKind.AUDIO.dirName}")
            assertTrue(dir.mkdirs())
            val r = publicDirInRoot(root, MediaKind.AUDIO, mutableSetOf())
            assertEquals(dir.path, r?.path)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun publicDirInReturnsNullForReadOnlyDirectory() {
        val root = tempDir("ff_pub_root")
        val dir = File(root, "Download/FormatExport/${MediaKind.AUDIO.dirName}")
        try {
            assertTrue(dir.mkdirs())
            if (!makeReadOnly(dir)) return // 当前环境构造不出该场景（Windows / root）
            assertTrue("前提：目录确实已存在", dir.exists())
            assertNull(publicDirInRoot(root, MediaKind.AUDIO, mutableSetOf()))
        } finally {
            makeWritable(dir)
            root.deleteRecursively()
        }
    }

    // ---------- OutputPlan ----------

    @Test
    fun needsExportOnlyWhenMovingIsRequired() {
        val none = OutputPlan(path = "/a/b.mp4")
        assertFalse(none.needsExport)
        val saf = OutputPlan(path = "/a/b.mp4", safTreeUri = "content://tree/1")
        assertTrue(saf.needsExport)
        val mediaStore = OutputPlan(
            path = "/a/b.mp4",
            mediaStoreDir = "Download/FormatExport/video",
        )
        assertTrue(mediaStore.needsExport)
    }

    /// 把 [dir] 改成不可写（模拟 Android 上"目录存在但没权限写"）。
    /// 返回 false = 当前环境构造不出该场景（Windows 无 chmod、root 无视权限位）。
    private fun makeReadOnly(dir: File): Boolean {
        return try {
            val chmod = ProcessBuilder("chmod", "500", dir.path).start()
            chmod.waitFor()
            if (chmod.exitValue() != 0) return false
            val id = ProcessBuilder("id", "-u").start()
            val uid = id.inputStream.bufferedReader().use { it.readText() }.trim()
            id.waitFor()
            uid != "0"
        } catch (_: Exception) {
            false
        }
    }

    private fun makeWritable(dir: File) {
        try {
            ProcessBuilder("chmod", "700", dir.path).start().waitFor()
        } catch (_: Exception) {
        }
    }
}
