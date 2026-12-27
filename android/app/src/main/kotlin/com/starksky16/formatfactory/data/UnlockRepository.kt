package com.starksky16.formatfactory.data

import com.starksky16.formatfactory.domain.kKgmExtensions
import com.starksky16.formatfactory.domain.kKwmExtensions
import com.starksky16.formatfactory.domain.kQmcExtensions
import com.starksky16.formatfactory.unlock.KgmUnlocker
import com.starksky16.formatfactory.unlock.KwmUnlocker
import com.starksky16.formatfactory.unlock.NcmUnlocker
import com.starksky16.formatfactory.unlock.QmcUnlocker
import java.io.File

/// 音乐脱壳入口（原 Dart 的 UnlockApi MethodChannel，迁纯 Kotlin 后直接按格式路由到各解锁类）。
class UnlockRepository {

    /// 脱壳结果：真实产出文件路径与真实音频扩展名。
    data class Result(val path: String, val ext: String)

    /// 通用脱壳入口：按 [format]（源扩展名）路由到对应原生实现。
    /// 读 [src]，把解出的原始音频写到 [destDir] 目录，返回真实文件路径与扩展名。
    fun unlockMusic(format: String, src: String, destDir: String): Result {
        val source = File(src)
        val dest = File(destDir)
        return when {
            format == "ncm" -> {
                val r = NcmUnlocker.unlock(source, dest)
                Result(r.outputPath, r.ext)
            }

            kQmcExtensions.contains(format) -> {
                val r = QmcUnlocker.unlock(source, dest, format)
                Result(r.outputPath, r.ext)
            }

            kKgmExtensions.contains(format) -> {
                val r = KgmUnlocker.unlock(source, dest, format == "vpr")
                Result(r.outputPath, r.ext)
            }

            kKwmExtensions.contains(format) -> {
                val r = KwmUnlocker.unlock(source, dest)
                Result(r.outputPath, r.ext)
            }

            else -> throw IllegalArgumentException("暂不支持的脱壳格式：.$format")
        }
    }
}
