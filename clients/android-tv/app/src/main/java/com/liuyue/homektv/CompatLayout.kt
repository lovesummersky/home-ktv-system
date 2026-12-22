package com.liuyue.homektv

import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 手机 / 平板 / 电视的显示兼容判定与紧凑布局尺寸计算。
 *
 * 电视盒子通常 960x540dp 起，短边 >= 480dp；手机无论横竖屏短边都在 320-430dp。
 * 兼容模式下用竖排紧凑布局 + 可滚动容器，二维码按屏幕可用空间等比缩放，避免小屏被裁掉一半。
 */
object CompatLayout {
    const val COMPACT_SHORT_SIDE_DP = 480f
    const val MIN_QR_DP = 104f
    const val MAX_QR_DP = 216f
    const val QR_WIDTH_RATIO = 0.62f
    // 高度方向还要容纳标题、状态胶囊、地址、按钮与提示文字，所以比例留得更保守
    const val QR_HEIGHT_RATIO = 0.34f

    fun isCompactScreen(widthDp: Float, heightDp: Float): Boolean {
        if (widthDp <= 0f || heightDp <= 0f) return false
        return min(widthDp, heightDp) < COMPACT_SHORT_SIDE_DP
    }

    /** 优先级：启动参数显式指定 > 本地保存的开关 > 按屏幕尺寸自动判断。 */
    fun resolveCompatMode(explicit: Boolean?, stored: Boolean?, compactScreen: Boolean): Boolean {
        return explicit ?: stored ?: compactScreen
    }

    /**
     * 计算二维码边长（像素）。同时受屏幕宽度与高度约束：
     * 竖屏时宽度是瓶颈，横屏时高度是瓶颈，保证二维码 + 卡片文字都在可视区域内。
     */
    fun qrSizePx(widthPx: Int, heightPx: Int, density: Float): Int {
        val d = if (density <= 0f) 1f else density
        if (widthPx <= 0 || heightPx <= 0) return (140f * d).roundToInt()
        val widthDp = widthPx / d
        val heightDp = heightPx / d
        val sizeDp = min(widthDp * QR_WIDTH_RATIO, heightDp * QR_HEIGHT_RATIO)
            .coerceIn(MIN_QR_DP, MAX_QR_DP)
        return (sizeDp * d).roundToInt().coerceAtLeast(48)
    }
}
