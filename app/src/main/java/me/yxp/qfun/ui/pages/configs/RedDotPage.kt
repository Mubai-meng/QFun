package me.yxp.qfun.ui.pages.configs

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import me.yxp.qfun.conf.RedDotConfig
import me.yxp.qfun.ui.components.listitems.SwitchItem
import me.yxp.qfun.ui.components.scaffold.ConfigPageScaffold

@Composable
fun RedDotPage(
    currentConfig: RedDotConfig,
    onSave: (RedDotConfig) -> Unit,
    onDismiss: () -> Unit
) {
    var tabBadge by remember(currentConfig) { mutableStateOf(currentConfig.tabBadge) }
    var redTouch by remember(currentConfig) { mutableStateOf(currentConfig.redTouch) }
    var textView by remember(currentConfig) { mutableStateOf(currentConfig.redTouchTextView) }

    ConfigPageScaffold(
        title = "去除各种红点",
        configData = RedDotConfig(tabBadge, redTouch, textView),
        onSave = onSave,
        onDismiss = onDismiss
    ) {
        SwitchItem(
            title = "底部导航角标",
            description = "消息页、联系人页下方的数字角标与小圆点",
            checked = tabBadge,
            onCheckedChange = { tabBadge = it }
        )
        SwitchItem(
            title = "天枢红点",
            description = "侧边栏、联系人等位置的运营红点",
            checked = redTouch,
            onCheckedChange = { redTouch = it }
        )
        SwitchItem(
            title = "列表项红点",
            description = "直接绘制在文字控件上的红点",
            checked = textView,
            onCheckedChange = { textView = it }
        )
    }
}
