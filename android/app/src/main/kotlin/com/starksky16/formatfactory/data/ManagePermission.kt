package com.starksky16.formatfactory.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import java.io.File

/// "文件管理权限"模式共用助手（原 Dart ManagePermission，去掉 permission_handler，
/// 授权请求由 UI 层的 ActivityResult 负责，这里只做判定）。
///
/// 判定按系统版本彻底两套逻辑、互不混用（单一事实源）：
///  - Android 11+：只信原生 Environment.isExternalStorageManager()（经 StorageRepository）。
///  - Android 10 及以下：实测公共存储可读（不采信 runtime 权限状态）。
class ManagePermission(
    private val context: Context,
    private val storage: StorageRepository,
) {

    /// 是否 Android 11+（API 30+）。判定源 = 原生 Build.VERSION.SDK_INT。
    val isAndroid11Plus: Boolean
        get() = storage.sdkInt >= 30

    /// 实测共享存储可读（Android 10 及以下低版本的权威判定源）。
    ///
    /// 等价 Dart `Directory('/storage/emulated/0/').listSync().take(1)`：
    /// 能列出目录即 true（空目录也算可读），列不出来（权限不足 / 目录不存在）为 false。
    /// Java 的 File.list() 在 I/O 错误或非目录时返回 null、目录可读但为空时返回空数组。
    fun canReadSharedStorage(): Boolean {
        return try {
            File("/storage/emulated/0/").list() != null
        } catch (_: Exception) {
            false
        }
    }

    /// 是否已授予（Android 11+ 走原生 API，低版本走实测）。
    fun isGranted(): Boolean {
        if (isAndroid11Plus) return storage.isExternalStorageManager()
        return canReadSharedStorage()
    }

    /// Android 10 及以下：是否已持有经典存储权限（READ_EXTERNAL_STORAGE）。
    /// 只查不请求；minSdk 24 可直接用 Context.checkSelfPermission（API 23+）。
    fun hasLegacyStoragePermission(): Boolean {
        return context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
    }

    /// Android 10 及以下：是否已持有经典写权限（WRITE_EXTERNAL_STORAGE）。
    fun hasLegacyWritePermission(): Boolean {
        return context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
    }

    /// Android 9 及以下：默认目录（Download/FormatExport）直写需要的经典存储权限
    /// 是否还没拿到。Android 10 起走 MediaStore，不需要此权限。
    ///
    /// 供 UI 在提交任务前决定是否拉起系统权限请求（对应旧版
    /// `ManagePermission.ensureLegacyStorageForPublicOutput()` 里的 request 行为）。
    fun needsLegacyStoragePermission(): Boolean {
        if (storage.sdkInt >= 29) return false
        return !(hasLegacyStoragePermission() && hasLegacyWritePermission())
    }

    /// Android 10 及以下：把文件写进公共 `Download/` 需要经典存储权限。
    /// Android 11+ 无需此权限：无权限时会退回 MediaStore 导入（见 FileStore）。
    /// 返回是否已可用；**不发起任何权限请求**（UI 层拿到 false 后再走
    /// ActivityResult / 跳到系统设置页申请）。
    fun ensureLegacyStorageForPublicOutput(): Boolean {
        if (storage.sdkInt >= 29) return true // Android 10+ 走 MediaStore
        if (canReadSharedStorage()) return true
        if (hasLegacyStoragePermission() && canReadSharedStorage()) return true
        return false
    }
}
