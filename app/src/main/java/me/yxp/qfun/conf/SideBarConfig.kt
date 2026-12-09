package me.yxp.qfun.conf

import kotlinx.serialization.Serializable

/**
 * 侧边栏精简配置。
 *
 * [visibleIds] 为空表示不做任何过滤（保持原样）；
 * 非空时仅保留集合内的入口（pluginId 见 [me.yxp.qfun.hook.purify.SimpleSideBar]）。
 */
@Serializable
data class SideBarConfig(
    val visibleIds: Set<String> = emptySet()
)
