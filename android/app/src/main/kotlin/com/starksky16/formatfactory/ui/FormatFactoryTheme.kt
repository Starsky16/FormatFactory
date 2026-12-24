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

/// Material 3 主题：由种子色派生亮/暗两套配色；跟随系统切换。
@Composable
fun FormatFactoryTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    // 不依赖 material-color-utilities 动态取色，保持与 Flutter 版 fromSeed 的观感接近：
    // 用种子色直接作主色，其余从派生/中性色补齐。
    val colorScheme = if (darkTheme) {
        darkColorScheme(
            primary = SeedColor,
            secondary = Color(0xFF4DB6AC),
            tertiary = Color(0xFF81C784),
        )
    } else {
        lightColorScheme(
            primary = SeedColor,
            secondary = Color(0xFF26A69A),
            tertiary = Color(0xFF66BB6A),
        )
    }
    MaterialTheme(colorScheme = colorScheme, content = content)
}
