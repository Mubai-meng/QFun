package me.yxp.qfun.ui.feature.config.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import me.yxp.qfun.conf.SideBarConfig
import me.yxp.qfun.ui.designsystem.components.lists.QFunSection
import me.yxp.qfun.ui.designsystem.components.lists.SelectionRow
import me.yxp.qfun.ui.designsystem.components.templates.ConfigPageScaffold

private data class SideBarEntry(
    val id: String,
    val title: String,
    val desc: String
)

/**
 * 宿主 9.1.25 侧边栏入口清单，id 取自 QQSettingMeConstant 中的 pluginId 常量。
 * 宿主调整入口时这里可能对不上，未匹配到的条目会原样保留，不会误删。
 */
private val SIDE_BAR_ENTRIES = listOf(
    SideBarEntry("d_zplan", "超级QQ秀", "d_zplan"),
    SideBarEntry("d_my_game", "我的游戏", "d_my_game"),
    SideBarEntry("d_smallworld", "我的小世界", "d_smallworld"),
    SideBarEntry("d_vip_identity", "会员", "d_vip_identity"),
    SideBarEntry("d_qqwallet", "钱包", "d_qqwallet"),
    SideBarEntry("d_financial", "财富小金库", "d_financial"),
    SideBarEntry("d_decoration", "个性装扮", "d_decoration"),
    SideBarEntry("d_intimate_space", "亲密空间", "d_intimate_space"),
    SideBarEntry("d_vip_card", "王卡", "d_vip_card"),
    SideBarEntry("d_album", "相册", "d_album"),
    SideBarEntry("d_favorite", "收藏", "d_favorite"),
    SideBarEntry("d_document", "文件", "d_document"),
    SideBarEntry("d_video", "我的视频", "d_video")
)

@Composable
fun SideBarConfigPage(
    currentConfig: SideBarConfig,
    onSave: (SideBarConfig) -> Unit,
    onBack: () -> Unit
) {
    val allIds = remember { SIDE_BAR_ENTRIES.map { it.id }.toSet() }

    var selected by remember(currentConfig) {
        mutableStateOf(
            currentConfig.visibleIds.takeIf { it.isNotEmpty() } ?: allIds
        )
    }

    val isAllSelected = selected.containsAll(allIds)

    ConfigPageScaffold(
        title = "精简侧边栏",
        onBack = onBack,
        onSave = { onSave(SideBarConfig(if (isAllSelected) emptySet() else selected)) }
    ) {
        QFunSection {
            SIDE_BAR_ENTRIES.forEach { entry ->
                SelectionRow(
                    title = entry.title,
                    subtitle = entry.desc,
                    isSelected = selected.contains(entry.id),
                    roleType = Role.Checkbox,
                    onClick = {
                        selected = selected.toMutableSet().apply {
                            if (!add(entry.id)) remove(entry.id)
                        }
                    }
                )
            }
        }
    }
}
