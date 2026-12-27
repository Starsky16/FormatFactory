@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.starksky16.formatfactory.ui

import com.starksky16.formatfactory.domain.MediaInfo

/// 用户从系统文件选择器 / 内建浏览器挑出来的一个媒体文件。
/// FFprobe 的结果异步塞进 [info]，界面据此显示时长/分辨率。
data class PickedMedia(
    val path: String,
    val name: String,
    val sizeBytes: Int,
    /// FFprobe 结果；null 表示读取失败（可能是不支持的格式）。
    val info: MediaInfo? = null,
    /// 是否还在读信息（界面显示占位文案）。
    val probing: Boolean = true,
)
