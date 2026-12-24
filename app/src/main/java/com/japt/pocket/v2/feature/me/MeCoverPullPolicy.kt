package com.japt.pocket.v2.feature.me

import androidx.compose.ui.unit.dp

/** 下拉封面时，封面最多额外展开的高度。 */
internal val MeCoverMaxPull = 84.dp

/** 手指位移到封面增幅的阻尼，避免轻轻一拉就突然变很高。 */
internal const val ME_COVER_PULL_RESISTANCE = 0.42f

/**
 * 计算封面下拉后的额外高度（px）。
 * 只接受继续向下拉的正向位移；到达上限后保持不变。
 */
internal fun nextMeCoverPull(currentPx: Float, dragPx: Float, maxPx: Float): Float {
    if (maxPx <= 0f) return 0f
    val current = currentPx.coerceIn(0f, maxPx)
    if (dragPx <= 0f || current >= maxPx) return current
    return (current + dragPx * ME_COVER_PULL_RESISTANCE).coerceAtMost(maxPx)
}
