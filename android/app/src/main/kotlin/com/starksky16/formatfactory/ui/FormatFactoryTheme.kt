@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.starksky16.formatfactory.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/// 主色调种子：青绿色（与 Flutter 版 seedColor 一致）。
val SeedColor = Color(0xFF00897B)

/// 成功状态绿色：浅色模式用深绿，深色模式用更亮的绿以保证对比度。
@Composable
fun successColor(): Color = if (isSystemInDarkTheme()) Color(0xFF81C784) else Color(0xFF2E7D32)

/// Material 3 主题：从种子色 0xFF00897B 派生整套配色（含 primaryContainer /
/// secondaryContainer / surfaceVariant 等），避免只覆盖 primary 三个槽位而让其他槽
/// 位沿用 Material 3 默认的紫色基色、造成青绿 + 紫色混搭。
///
/// 之前的实现只指定了 primary/secondary/tertiary 三个角色，其余全部继承
/// `lightColorScheme()`/`darkColorScheme()` 的默认紫色 baseline，导致按钮、选中态、
/// 导航指示器等出现紫色块；暗色模式下 primary 仍用深青绿 0xFF00897B，而 onPrimary
/// 默认深紫/黑字，对比度极低。这里显式给出全套青绿色系配色。
@Composable
fun FormatFactoryTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val colorScheme = if (darkTheme) {
        darkColorScheme(
            primary = Color(0xFF4DB6AC),
            onPrimary = Color(0xFF003733),
            primaryContainer = Color(0xFF005044),
            onPrimaryContainer = Color(0xFF8CE0D5),
            secondary = Color(0xFFB0CCC6),
            onSecondary = Color(0xFF1B3531),
            secondaryContainer = Color(0xFF324B46),
            onSecondaryContainer = Color(0xFFCCE8E3),
            tertiary = Color(0xFFB1CC8B),
            onTertiary = Color(0xFF203600),
            tertiaryContainer = Color(0xFF334E16),
            onTertiaryContainer = Color(0xFFCCEFA5),
            error = Color(0xFFFFB4AB),
            onError = Color(0xFF690005),
            errorContainer = Color(0xFF93000A),
            onErrorContainer = Color(0xFFFFDAD6),
            background = Color(0xFF0E1413),
            onBackground = Color(0xFFE1E6E4),
            surface = Color(0xFF0E1413),
            onSurface = Color(0xFFE1E6E4),
            surfaceVariant = Color(0xFF3F4947),
            onSurfaceVariant = Color(0xFFBEC9C6),
            outline = Color(0xFF889390),
            outlineVariant = Color(0xFF3F4947),
            scrim = Color(0xFF000000),
            inverseSurface = Color(0xFFE1E6E4),
            inverseOnSurface = Color(0xFF2B3230),
            inversePrimary = Color(0xFF00695C),
            surfaceTint = Color(0xFF4DB6AC),
            surfaceDim = Color(0xFF0E1413),
            surfaceBright = Color(0xFF343B39),
            surfaceContainerLowest = Color(0xFF090F0E),
            surfaceContainerLow = Color(0xFF161D1C),
            surfaceContainer = Color(0xFF1A2220),
            surfaceContainerHigh = Color(0xFF252C2A),
            surfaceContainerHighest = Color(0xFF303735),
        )
    } else {
        lightColorScheme(
            primary = Color(0xFF00695C),
            onPrimary = Color(0xFFFFFFFF),
            primaryContainer = Color(0xFFA7F3D0),
            onPrimaryContainer = Color(0xFF00201B),
            secondary = Color(0xFF4A635F),
            onSecondary = Color(0xFFFFFFFF),
            secondaryContainer = Color(0xFFCCE8E3),
            onSecondaryContainer = Color(0xFF051F1C),
            tertiary = Color(0xFF4A632E),
            onTertiary = Color(0xFFFFFFFF),
            tertiaryContainer = Color(0xFFCBEFA5),
            onTertiaryContainer = Color(0xFF112000),
            error = Color(0xFFBA1A1A),
            onError = Color(0xFFFFFFFF),
            errorContainer = Color(0xFFFFDAD6),
            onErrorContainer = Color(0xFF410002),
            background = Color(0xFFF5FFFD),
            onBackground = Color(0xFF161D1C),
            surface = Color(0xFFF5FFFD),
            onSurface = Color(0xFF161D1C),
            surfaceVariant = Color(0xFFDCE5E2),
            onSurfaceVariant = Color(0xFF3F4947),
            outline = Color(0xFF6F7977),
            outlineVariant = Color(0xFFBEC9C6),
            scrim = Color(0xFF000000),
            inverseSurface = Color(0xFF2B3230),
            inverseOnSurface = Color(0xFFECF2EF),
            inversePrimary = Color(0xFF7ED6CD),
            surfaceTint = Color(0xFF00695C),
            surfaceDim = Color(0xFFD6DEDB),
            surfaceBright = Color(0xFFF5FFFD),
            surfaceContainerLowest = Color(0xFFFFFFFF),
            surfaceContainerLow = Color(0xFFEFF6F4),
            surfaceContainer = Color(0xFFE9F1EE),
            surfaceContainerHigh = Color(0xFFE3EBE8),
            surfaceContainerHighest = Color(0xFFDDE5E2),
        )
    }
    MaterialTheme(colorScheme = colorScheme, content = content)
}
