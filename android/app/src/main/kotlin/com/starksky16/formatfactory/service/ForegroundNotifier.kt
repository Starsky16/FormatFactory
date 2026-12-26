package com.starksky16.formatfactory.service

import android.content.Context
import android.util.Log
import com.starksky16.formatfactory.data.StorageRepository

/// 前台通知封装（原 flutter_foreground_task 插件的原生替代）。
///
/// 作用：
///  1. 转码时启动“前台服务”提高进程优先级，切后台/锁屏不会被系统杀掉
///  2. 通知栏展示实时进度（文本百分比）
class ForegroundNotifier(
    private val context: Context,
    private val storage: StorageRepository,
) {
    @Volatile
    private var started = false

    val isStarted: Boolean
        get() = started

    /// 应用启动时初始化通知通道（在 Application 里调用一次）。
    fun init() {
        MediaProcessingService.ensureChannel(context)
    }

    /// 启动前台服务。重复调用安全。
    suspend fun start() {
        if (started) return
        try {
            // Android 15+ 用转码专用的 mediaProcessing 类型——dataSync 在
            // Android 15/16 对转码类场景限制收紧（实测挂后台进程被冻结）。
            // 类型分支在 MediaProcessingService.onStartCommand 里按 SDK 选择。
            MediaProcessingService.start(context)
            started = true
        } catch (e: Exception) {
            started = false // 失败不阻塞转换，只是没有后台保活/通知
            Log.w("ForegroundNotifier", "ForegroundNotifier.start 失败：$e（后台转码可能被系统暂停）")
        }
    }

    /// 更新通知内容（标题 + 文本）。
    suspend fun update(title: String, text: String?) {
        if (!started) return
        try {
            MediaProcessingService.update(context, title, text)
        } catch (_: Exception) {
        }
    }

    /// 停止前台服务并移除通知。
    suspend fun stop() {
        if (!started) return
        started = false
        try {
            MediaProcessingService.stop(context)
        } catch (_: Exception) {
        }
    }
}
