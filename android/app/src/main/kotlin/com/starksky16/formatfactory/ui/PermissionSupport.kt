@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.starksky16.formatfactory.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.net.toUri
import com.starksky16.formatfactory.data.AppSettings
import com.starksky16.formatfactory.data.ManagePermission
import org.koin.compose.koinInject

/// 请求“所有文件访问 / 经典存储权限”的 Compose 辅助：
///  - Android 11+ 打开 ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION 系统页；
///  - Android 10 及以下请求 READ/WRITE_EXTERNAL_STORAGE；
///    若用户已“不再询问”（永久拒绝），跳转应用设置页让用户手动开启。
/// 返回一个触发函数；结果通过 [onResult] 回调（再次检查 isGranted）。
@Composable
fun rememberStoragePermissionRequest(onResult: (Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    val permission: ManagePermission = koinInject()

    val manageLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { onResult(permission.isGranted()) }

    val legacyLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        // 经典存储权限是被永久拒绝（点了“不再询问”）时系统不会再弹框，
        // 只能去应用设置页手动开启；这里补上旧版 ensureGranted() 的引导。
        if (!permission.isGranted() && !canRequestLegacyAgain(context)) {
            openAppDetailsSettings(context)
        }
        onResult(permission.isGranted())
    }

    return remember {
        {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    "package:${context.packageName}".toUri(),
                )
                try {
                    manageLauncher.launch(intent)
                } catch (_: Exception) {
                    try {
                        manageLauncher.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                    } catch (_: Exception) {
                    }
                }
            } else {
                legacyLauncher.launch(
                    arrayOf(
                        Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE,
                    )
                )
            }
        }
    }
}

/// Android 9 及以下：默认输出目录（Download/FormatExport）直写需要经典存储权限。
///
/// 提交转换前调用：若当前目标不是默认目录、系统版本 >= Android 10（走 MediaStore），
/// 或权限已经拿到，就立即执行 [onReady]；否则先拉起系统权限请求，拿到结果（无论
/// 允许/拒绝）后执行 [onReady]。被拒绝也继续，由 FileStore 退回 MediaStore 兜底。
@Composable
fun rememberLegacyStorageGate(): (target: String, onReady: () -> Unit) -> Unit {
    val context = LocalContext.current
    val permission: ManagePermission = koinInject()
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        val action = pending
        pending = null
        if (!permission.isGranted() && !canRequestLegacyAgain(context)) {
            openAppDetailsSettings(context)
        }
        action?.invoke()
    }

    return remember {
        { target, onReady ->
            if (target != AppSettings.TARGET_DEFAULT || !permission.needsLegacyStoragePermission()) {
                onReady()
            } else {
                pending = onReady
                try {
                    launcher.launch(
                        arrayOf(
                            Manifest.permission.READ_EXTERNAL_STORAGE,
                            Manifest.permission.WRITE_EXTERNAL_STORAGE,
                        )
                    )
                } catch (_: Exception) {
                    pending = null
                    onReady()
                }
            }
        }
    }
}

/// 经典存储权限是否还能再次弹框请求（false = 被永久拒绝）。
private fun canRequestLegacyAgain(context: Context): Boolean {
    val activity = context.findActivity() ?: return true
    return ActivityCompat.shouldShowRequestPermissionRationale(
        activity,
        Manifest.permission.WRITE_EXTERNAL_STORAGE,
    )
}

private fun openAppDetailsSettings(context: Context) {
    try {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            "package:${context.packageName}".toUri(),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    } catch (_: Exception) {
        // 个别 ROM 没有该页面，忽略
    }
}

private fun Context.findActivity(): Activity? {
    var ctx: Context = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}
