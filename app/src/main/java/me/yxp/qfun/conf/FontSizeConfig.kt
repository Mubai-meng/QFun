package me.yxp.qfun.conf

import kotlinx.serialization.Serializable

/**
 * 全局显示配置：**字号**与**整体布局**是两个互相独立的维度。
 *
 * - [fontScale]：只作用于文字。底层只改 DisplayMetrics.scaledDensity 与
 *   Configuration.fontScale，density 保持原值，因此控件高度、间距、图标位置都不动。
 * - [layoutEnabled] / [layoutScale]：整体等比缩放。底层改 density 与 densityDpi，
 *   dp 与 sp 一起放大（等价于把整个界面按比例缩放），文字也会跟着变大。
 *
 * 两者可叠加：最终文字倍率 = [fontScale] × [layoutScale]。
 * 都为 1.0（且布局缩放关闭）时完全不干预宿主。
 */
@Serializable
data class FontSizeConfig(
    val fontScale: Float = 1.0f,
    val layoutEnabled: Boolean = false,
    val layoutScale: Float = 1.0f
) {
    companion object {
        const val FONT_MIN = 0.50f
        const val FONT_MAX = 3.00f
        const val LAYOUT_MIN = 0.50f
        const val LAYOUT_MAX = 2.00f
    }
}
