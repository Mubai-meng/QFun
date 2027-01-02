package me.yxp.qfun.ui.feature.config.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import me.yxp.qfun.conf.RedDotConfig
import me.yxp.qfun.ui.designsystem.components.lists.QFunSection
import me.yxp.qfun.ui.designsystem.components.lists.SwitchRow
import me.yxp.qfun.ui.designsystem.components.templates.ConfigPageScaffold

@Composable
fun RedDotConfigPage(
    currentConfig: RedDotConfig,
    onSave: (RedDotConfig) -> Unit,
    onBack: () -> Unit
) {
    var tabBadge by remember(currentConfig) { mutableStateOf(currentConfig.tabBadge) }
    var redTouch by remember(currentConfig) { mutableStateOf(currentConfig.redTouch) }
    var textView by remember(currentConfig) { mutableStateOf(currentConfig.redTouchTextView) }

    ConfigPageScaffold(
        title = "去除各种红点",
        onBack = onBack,
        onSave = {
            onSave(
                RedDotConfig(
                    tabBadge = tabBadge,
                    redTouch = redTouch,
                    redTouchTextView = textView
                )
            )
        }
    ) {
        QFunSection {
            SwitchRow(
                title = "底部导航角标",
                description = "消息页、联系人页下方的数字角标与小圆点",
                checked = tabBadge,
                onCheckedChange = { tabBadge = it }
            )
            SwitchRow(
                title = "天枢红点",
                description = "侧边栏、联系人等位置的运营红点",
                checked = redTouch,
                onCheckedChange = { redTouch = it }
            )
            SwitchRow(
                title = "列表项红点",
                description = "直接绘制在文字控件上的红点",
                checked = textView,
                onCheckedChange = { textView = it }
            )
        }
    }
}
