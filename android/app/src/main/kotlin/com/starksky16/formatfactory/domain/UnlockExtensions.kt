package com.starksky16.formatfactory.domain

/// QQ 音乐 QMC 系列（qmc1 掩码 + qmc2 map/rc4）。
val kQmcExtensions: Set<String> = setOf(
    "qmc0", "qmc2", "qmc3", "qmcflac", "qmcogg",
    "mgg", "mgg0", "mgg1", "mggl",
    "mflac", "mflac0", "mflach",
)

/// 酷狗 KGM 系列（纯本地 XOR，无需外部密钥）。
val kKgmExtensions: Set<String> = setOf("kgm", "kgma", "vpr")

/// 酷我 KWM：仅 v1（纯离线 XOR）；v2 需设备密钥，原生侧检测到会明确报错。
val kKwmExtensions: Set<String> = setOf("kwm")

/// 文件选择/浏览器里允许的全部加密音乐扩展名。
/// 顺序与 Dart 版一致：ncm + QMC + KGM + KWM。
val kAllUnlockExtensions: List<String> = listOf("ncm") +
    kQmcExtensions + kKgmExtensions + kKwmExtensions

/// 从路径中提取脱壳后缀。
///
/// 规则：只取最后一段文件名，按 '.' 分割后从右往左扫描各段（跳过最后一段——那是真实
/// 容器后缀），命中 [kAllUnlockExtensions] 之一即返回（小写）；均未命中则退化为传统
/// 取最后一个后缀（兼容普通文件）；没有后缀返回空串。
fun unlockExtensionOf(path: String): String {
    val name = if (path.contains('/')) path.substring(path.lastIndexOf('/') + 1) else path
    val parts = name.split('.')
    if (parts.size < 2) return ""
    for (i in parts.size - 2 downTo 0) {
        val seg = parts[i].lowercase()
        if (kAllUnlockExtensions.contains(seg)) return seg
    }
    return parts.last().lowercase()
}
