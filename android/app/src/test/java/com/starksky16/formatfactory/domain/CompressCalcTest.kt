package com.starksky16.formatfactory.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/// 视频压缩/裁剪/分段的纯函数单元测试。
/// 覆盖：时间输入容错解析、有效时长（越界夹取）、按目标体积算视频码率
///（含音频降档与"目标过小"判错）、分段边界（含与裁剪叠加）。
class CompressCalcTest {

    // ---------- parseClockInput ----------

    @Test
    fun parseClockInput_threeValidForms() {
        assertEquals(5025.0, parseClockInput("1:23:45")!!, 0.0)
        assertEquals(754.0, parseClockInput("12:34")!!, 0.0)
        assertEquals(90.0, parseClockInput("90")!!, 0.0)
    }

    @Test
    fun parseClockInput_fractionalSeconds() {
        assertEquals(90.5, parseClockInput("1:30.5")!!, 0.001)
        assertEquals(2.5, parseClockInput("2.5")!!, 0.001)
    }

    @Test
    fun parseClockInput_trimsWhitespace() {
        assertEquals(754.0, parseClockInput("  12:34  ")!!, 0.0)
    }

    @Test
    fun parseClockInput_invalidReturnsNull() {
        assertNull(parseClockInput(""))
        assertNull(parseClockInput("abc"))
        assertNull(parseClockInput("-5"))
        assertNull(parseClockInput("1:-2:3"))
        assertNull(parseClockInput("1:2:3:4")) // 段数太多
        assertNull(parseClockInput("1:x:3"))
    }

    // ---------- effectiveDuration ----------

    @Test
    fun effectiveDuration_noTrimReturnsSource() {
        val source = 1920.0 // 32 分钟
        assertEquals(source, effectiveDuration(source), 1e-6)
        assertEquals(
            source,
            effectiveDuration(sourceDuration = source, trimStart = "", trimEnd = ""),
            1e-6,
        )
    }

    @Test
    fun effectiveDuration_normalTrim() {
        val source = 1920.0
        assertEquals(
            60.0,
            effectiveDuration(sourceDuration = source, trimStart = "10", trimEnd = "70"),
            1e-6,
        )
    }

    @Test
    fun effectiveDuration_endClampedToSource() {
        val source = 1920.0
        assertEquals(
            source,
            effectiveDuration(sourceDuration = source, trimStart = "0", trimEnd = "99:00"),
            1e-6,
        )
    }

    @Test
    fun effectiveDuration_startOutOfRangeFallsBack() {
        val source = 1920.0
        assertEquals(
            source,
            effectiveDuration(sourceDuration = source, trimStart = "99:00", trimEnd = "100:00"),
            1e-6,
        )
    }

    @Test
    fun effectiveDuration_endBeforeStartFallsBack() {
        val source = 1920.0
        assertEquals(
            source,
            effectiveDuration(sourceDuration = source, trimStart = "60", trimEnd = "30"),
            1e-6,
        )
    }

    @Test
    fun effectiveDuration_invalidSideIgnored() {
        val source = 1920.0
        // 结束非法 → 只裁开头
        assertEquals(
            source - 10,
            effectiveDuration(sourceDuration = source, trimStart = "10", trimEnd = "abc"),
            1e-6,
        )
        // 开始非法 → 只裁结尾
        assertEquals(
            60.0,
            effectiveDuration(sourceDuration = source, trimStart = "", trimEnd = "60"),
            1e-6,
        )
    }

    @Test
    fun effectiveDuration_nonPositiveSourceReturnsZero() {
        assertEquals(0.0, effectiveDuration(0.0), 0.0)
    }

    // ---------- calcVideoBitrateKbps ----------

    @Test
    fun calcVideoBitrateKbps_normalTarget() {
        // 手算：50 MiB / 300s → 总码率 1398.1 kbps，扣 2% 封装开销与 128k 音频
        val target50MiB = 50 * 1024 * 1024
        val kbps = calcVideoBitrateKbps(
            targetBytes = target50MiB,
            durationSeconds = 300.0,
        )
        // (52428800*8/300/1000)*0.98 - 128 ≈ 1242
        assertEquals(1242, kbps)
    }

    @Test
    fun calcVideoBitrateKbps_audioDropsTo64k() {
        // 目标使得总码率恰为 250 kbps：0.98*250-128=117 (<300) → 改用 64k：181
        val kbps = calcVideoBitrateKbps(
            targetBytes = 3125000, // 250 kbps @ 100s
            durationSeconds = 100.0,
        )
        assertEquals(181, kbps)
    }

    @Test
    fun calcVideoBitrateKbps_tooSmallReturnsNull() {
        assertNull(calcVideoBitrateKbps(targetBytes = 100 * 1000, durationSeconds = 300.0))
    }

    @Test
    fun calcVideoBitrateKbps_invalidInputsReturnNull() {
        val target50MiB = 50 * 1024 * 1024
        assertNull(calcVideoBitrateKbps(targetBytes = target50MiB, durationSeconds = 0.0))
        assertNull(calcVideoBitrateKbps(targetBytes = 0, durationSeconds = 300.0))
        assertNull(calcVideoBitrateKbps(targetBytes = -1, durationSeconds = 300.0))
    }

    @Test
    fun calcVideoBitrateKbps_keepsAudioAt300k() {
        // 总码率 436 kbps → 0.98*436-128 = 299.28 <300 会降档；
        // 用 437 → 300.26 ≥ 300 保持 128k 音频
        val kbps = calcVideoBitrateKbps(
            targetBytes = 437 * 1000 * 100 / 8,
            durationSeconds = 100.0,
        )
        assertEquals(300, kbps)
    }

    // ---------- segmentBounds ----------

    @Test
    fun segmentBounds_32MinutesInto10MinuteSegments() {
        val segs = segmentBounds(durationSeconds = 1920.0, segmentSeconds = 600.0)
        assertEquals(4, segs.size)
        assertEquals(0.0, segs[0].start, 1e-6)
        assertEquals(600.0, segs[0].end, 1e-6)
        assertEquals(600.0, segs[1].start, 1e-6)
        assertEquals(1200.0, segs[1].end, 1e-6)
        assertEquals(1200.0, segs[2].start, 1e-6)
        assertEquals(1800.0, segs[2].end, 1e-6)
        assertEquals(1800.0, segs[3].start, 1e-6)
        assertEquals(1920.0, segs[3].end, 1e-6)
    }

    @Test
    fun segmentBounds_segmentLongerThanSourceYieldsOne() {
        val segs = segmentBounds(durationSeconds = 300.0, segmentSeconds = 600.0)
        assertEquals(1, segs.size)
        assertEquals(0.0, segs.single().start, 1e-6)
        assertEquals(300.0, segs.single().end, 1e-6)
    }

    @Test
    fun segmentBounds_dropsMillisecondOverflowTail() {
        // remux 粗切产物的容器时长是 600.003628 这类毫秒溢出值：
        // ceil(1200.007/600)=3 会凭空多出一段 [1200, 1200.007]，
        // 该段 -ss 超界 + -c copy 产出乱时间戳垃圾文件，必须丢弃
        val segs = segmentBounds(
            durationSeconds = 600.003628 * 2,
            segmentSeconds = 600.0,
        )
        assertEquals(2, segs.size)
        assertEquals(1200.007, segs.last().end, 0.01)
    }

    @Test
    fun segmentBounds_singleMillisecondOverflow() {
        val segs = segmentBounds(durationSeconds = 600.003628, segmentSeconds = 600.0)
        assertEquals(1, segs.size)
        assertEquals(600.0036, segs.single().end, 0.01)
    }

    @Test
    fun segmentBounds_trimThenSplit() {
        // 裁出 5:00~25:00 共 1200s，每段 600s → 2 段
        val segs = segmentBounds(
            durationSeconds = 1920.0,
            segmentSeconds = 600.0,
            trimStart = "5:00",
            trimEnd = "25:00",
        )
        assertEquals(2, segs.size)
        assertEquals(300.0, segs[0].start, 1e-6)
        assertEquals(900.0, segs[0].end, 1e-6)
        assertEquals(900.0, segs[1].start, 1e-6)
        assertEquals(1500.0, segs[1].end, 1e-6)
    }

    @Test
    fun segmentBounds_trimEndClamped() {
        val segs = segmentBounds(
            durationSeconds = 1920.0,
            segmentSeconds = 600.0,
            trimEnd = "99:00",
        )
        assertEquals(4, segs.size)
        assertEquals(1920.0, segs.last().end, 1e-6)
    }

    @Test
    fun segmentBounds_invalidInputsReturnEmpty() {
        assertTrue(segmentBounds(durationSeconds = 1920.0, segmentSeconds = 0.0).isEmpty())
        assertTrue(segmentBounds(durationSeconds = 1920.0, segmentSeconds = -5.0).isEmpty())
        assertTrue(segmentBounds(durationSeconds = 0.0, segmentSeconds = 600.0).isEmpty())
    }

    // ---------- defaultTargetMB / compressEffectText ----------

    @Test
    fun defaultTargetMB_fortyPercentCeil() {
        // 100 MiB × 40% = 40 MB
        assertEquals(40, defaultTargetMB(100 * 1024 * 1024))
        // 小文件至少 1 MB
        assertEquals(1, defaultTargetMB(1024 * 1024 / 2))
    }

    @Test
    fun defaultTargetMB_unknownReturnsNull() {
        assertNull(defaultTargetMB(0))
        assertNull(defaultTargetMB(-1))
    }

    @Test
    fun compressEffectText_showsSizesAndPercent() {
        val text = compressEffectText(100 * 1024 * 1024, 50 * 1024 * 1024)
        assertTrue(text.contains("100 MB"))
        assertTrue(text.contains("50.0 MB"))
        assertTrue(text.contains("−50%"))
    }

    @Test
    fun compressEffectText_unknownOutputShowsPrefixOnly() {
        assertTrue(compressEffectText(1024 * 1024, 0).contains("→ ?"))
        assertTrue(compressEffectText(0, 100).isEmpty())
    }
}
