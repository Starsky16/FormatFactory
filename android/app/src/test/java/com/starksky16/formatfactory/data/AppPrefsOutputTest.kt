package com.starksky16.formatfactory.data

import com.starksky16.formatfactory.domain.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Test

/// 原 test/app_settings_output_test.dart 的 JVM 平移（只保留不依赖 Context 的纯逻辑）。
///
/// 平移说明：
///  - 已平移：默认输出目标、设置后所有类别统一生效（[AppSettings.targetOf]）、
///    旧版三类设置迁移判定（[resolveLegacyOutputTarget]）。
///  - **未平移（需 SharedPreferences / Riverpod Context，JVM 单测无 Robolectric）**：
///    setOutput / setPickerMode 等 setter 的持久化写入与 SharedPreferences 读取。
class AppPrefsOutputTest {

    @Test
    fun defaultOutputTarget_isDefaultForAllKinds() {
        val s = AppSettings()
        assertEquals(AppSettings.TARGET_DEFAULT, s.outputTarget)
        for (kind in MediaKind.entries) {
            assertEquals(AppSettings.TARGET_DEFAULT, s.targetOf(kind))
        }
    }

    @Test
    fun constantsMatchDart() {
        assertEquals("default", AppSettings.TARGET_DEFAULT)
        assertEquals("app", AppSettings.TARGET_APP)
    }

    @Test
    fun customOutputTarget_appliesToAllKinds() {
        val s = AppSettings(outputTarget = "/storage/emulated/0/Music")
        for (kind in MediaKind.entries) {
            assertEquals("/storage/emulated/0/Music", s.targetOf(kind))
        }
    }

    @Test
    fun migration_legacyUnifiedValueIsKept() {
        assertEquals(
            "content://saf/tree/abc",
            resolveLegacyOutputTarget(
                video = "content://saf/tree/abc",
                audio = "content://saf/tree/abc",
                image = "content://saf/tree/abc",
                currentTarget = null,
            ),
        )
    }

    @Test
    fun migration_legacyInconsistentFallsBackToDefault() {
        assertEquals(
            AppSettings.TARGET_DEFAULT,
            resolveLegacyOutputTarget(
                video = "content://saf/tree/abc",
                audio = "app",
                image = "content://saf/tree/abc",
                currentTarget = null,
            ),
        )
    }

    @Test
    fun migration_currentTargetWinsOverLegacy() {
        assertEquals(
            "app",
            resolveLegacyOutputTarget(
                video = "content://saf/tree/abc",
                audio = "content://saf/tree/abc",
                image = "content://saf/tree/abc",
                currentTarget = "app",
            ),
        )
    }
}
