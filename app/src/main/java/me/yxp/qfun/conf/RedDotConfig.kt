package me.yxp.qfun.conf

import kotlinx.serialization.Serializable

/**
 * 红点净化配置，按红点所在位置分别控制。
 *
 * - [tabBadge] 底部导航栏角标（QUIBadge 绘制层）
 * - [redTouch] 天枢红点（侧边栏 / 联系人等 tianshu.ui.RedTouch）
 * - [redTouchTextView] 直接绘制红点的文本控件（侧边栏入口、列表项）
 */
@Serializable
data class RedDotConfig(
    val tabBadge: Boolean = true,
    val redTouch: Boolean = true,
    val redTouchTextView: Boolean = true
)
