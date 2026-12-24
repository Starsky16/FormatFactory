package com.starksky16.formatfactory

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat
import com.starksky16.formatfactory.ui.FormatFactoryTheme
import com.starksky16.formatfactory.ui.HomeShell
import androidx.compose.ui.platform.LocalContext

/// 唯一 Activity：Compose 宿主。原 MainActivity 的存储/脱壳 MethodChannel 已迁为本地类调用，
/// SAF 目录选择改由各页面通过 rememberLauncherForActivityResult(OpenDocumentTree) 发起。
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            FormatFactoryTheme {
                RequestNotificationsPermission()
                HomeShell()
            }
        }
    }
}

/// Android 13+ 首次进入时请求通知权限（后台转码进度通知需要）；拒绝不影响功能。
@androidx.compose.runtime.Composable
private fun RequestNotificationsPermission() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val context = LocalContext.current
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }
    LaunchedEffect(Unit) {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}
