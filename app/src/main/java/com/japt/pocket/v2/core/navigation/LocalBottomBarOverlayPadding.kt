package com.japt.pocket.v2.core.navigation

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.dp

/**
 * 顶层功能页读取的悬浮底栏安全区。路由契约与安全区由核心层提供，
 * 导航壳负责提供实际值，具体功能页不再依赖 feature.navigation。
 */
internal val LocalBottomBarOverlayPadding = compositionLocalOf { 0.dp }
