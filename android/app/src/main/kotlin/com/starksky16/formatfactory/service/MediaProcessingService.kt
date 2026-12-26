package com.starksky16.formatfactory.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.starksky16.formatfactory.MainActivity
import com.starksky16.formatfactory.R

/// 前台保活服务：转码期间提高进程优先级并展示进度文字通知。
/// Android 15/16 对 dataSync 的转码场景限制收紧，API 35+ 用 mediaProcessing 类型；
/// 老系统用 dataSync（manifest 两个类型都已声明）。
class MediaProcessingService : Service() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        running = true
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "格式工厂"
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: "准备转换…"
        ensureChannel(this)
        val notification = buildNotification(this, title, text)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
                } else {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                }
                startForeground(NOTIFY_ID, notification, type)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFY_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIFY_ID, notification)
            }
        } catch (e: Exception) {
            // 通知权限/前台服务受限时不让崩溃，只是没有后台保活
            android.util.Log.w(TAG, "startForeground 失败：$e")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "MediaProcessingService"
        private const val CHANNEL_ID = "foreground_service"
        private const val NOTIFY_ID = 3001
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_TEXT = "text"

        @Volatile
        var running: Boolean = false
            private set

        @Volatile
        private var lastTitle: String = "格式工厂"

        @Volatile
        private var lastText: String = "准备转换…"

        fun start(context: Context) {
            lastTitle = "格式工厂"
            lastText = "准备转换…"
            val intent = Intent(context, MediaProcessingService::class.java).apply {
                putExtra(EXTRA_TITLE, lastTitle)
                putExtra(EXTRA_TEXT, lastText)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            running = true
        }

        /// 更新通知内容。
        ///
        /// 服务已在前台运行时直接 notify 已有通知（用 NotificationManagerCompat），不再
        /// startService：Android 8+ 对后台应用 startService 有限制，应用在后台时会被拦，
        /// 表现为进度通知停在初始文案不再刷新。通知尚未创建时（服务还没真正进入前台）
        /// 才回退到 startService 触发一次 onStartCommand 重建通知。
        fun update(context: Context, title: String, text: String?) {
            if (!running) return
            lastTitle = title
            lastText = text ?: ""
            try {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                // activeNotifications 是 API 23+（minSdk 24）；getNotificationChannel 是
                // API 26+，低版本没有通知通道，直接按“通知已存在”处理即可。
                val channelReady = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
                    nm.getNotificationChannel(CHANNEL_ID) != null
                if (channelReady && nm.activeNotifications.any { it.id == NOTIFY_ID }) {
                    nm.notify(NOTIFY_ID, buildNotification(context, lastTitle, lastText))
                } else {
                    val intent = Intent(context, MediaProcessingService::class.java).apply {
                        putExtra(EXTRA_TITLE, lastTitle)
                        putExtra(EXTRA_TEXT, lastText)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        context.startForegroundService(intent)
                    } else {
                        context.startService(intent)
                    }
                }
            } catch (_: Exception) {
                // 更新通知失败时忽略，任务继续
            }
        }

        fun stop(context: Context) {
            running = false
            try {
                context.stopService(Intent(context, MediaProcessingService::class.java))
            } catch (_: Exception) {
            }
        }

        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "转码进度",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "后台转码时的进度通知"
            }
            nm.createNotificationChannel(channel)
        }

        fun buildNotification(context: Context, title: String, text: String): Notification {
            ensureChannel(context)
            val openIntent = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(openIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()
        }
    }
}
