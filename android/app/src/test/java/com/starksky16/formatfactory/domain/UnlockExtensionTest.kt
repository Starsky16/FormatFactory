package com.starksky16.formatfactory.domain

import org.junit.Assert.assertEquals
import org.junit.Test

/// Issue #1：双后缀加密文件（如 `xxx.kgm.flac`）的脱壳后缀识别测试。
/// `unlockExtensionOf` 需从右往左扫描各段，跳过真实容器后缀命中加密壳。
/// 逐条平移自 test/unlock_extension_test.dart。
class UnlockExtensionTest {

    @Test
    fun kgmDoubleSuffixResolvesKgm() {
        assertEquals("kgm", unlockExtensionOf("/sdcard/a.kgm.flac"))
    }

    @Test
    fun kgmVariantsDoubleSuffix() {
        assertEquals("kgma", unlockExtensionOf("/sdcard/a.kgma.flac"))
    }

    @Test
    fun qmcDoubleSuffixResolvesQmcflac() {
        assertEquals("qmcflac", unlockExtensionOf("/sdcard/b.qmcflac.flac"))
    }

    @Test
    fun qmcDoubleSuffixResolvesQmc0() {
        assertEquals("qmc0", unlockExtensionOf("b.qmc0.mp3"))
    }

    @Test
    fun kwmDoubleSuffixResolvesKwm() {
        assertEquals("kwm", unlockExtensionOf("/sdcard/c.kwm.flac"))
    }

    @Test
    fun ncmDoubleSuffixResolvesNcm() {
        assertEquals("ncm", unlockExtensionOf("/sdcard/d.ncm.mp3"))
    }

    @Test
    fun singleSuffixNcm() {
        assertEquals("ncm", unlockExtensionOf("/sdcard/song.ncm"))
    }

    @Test
    fun noUnlockSuffixFallsBackToLastSuffix() {
        assertEquals("flac", unlockExtensionOf("/sdcard/album.flac"))
    }

    @Test
    fun multiLayerSuffixPicksInnermostShell() {
        assertEquals("kgm", unlockExtensionOf("/sdcard/album.2020.kgm.flac"))
    }

    @Test
    fun uppercaseSuffixMatchesCaseInsensitively() {
        assertEquals("kgm", unlockExtensionOf("/sdcard/A.KGM.FLAC"))
    }

    @Test
    fun directoryNameWithDotDoesNotInterfere() {
        assertEquals(
            "kgm",
            unlockExtensionOf("/storage/emulated/0/v1.2/Music/a.kgm.flac"),
        )
    }

    @Test
    fun noSuffixReturnsEmptyString() {
        assertEquals("", unlockExtensionOf("/sdcard/README"))
    }

    @Test
    fun emptyStringReturnsEmptyString() {
        assertEquals("", unlockExtensionOf(""))
    }
}
