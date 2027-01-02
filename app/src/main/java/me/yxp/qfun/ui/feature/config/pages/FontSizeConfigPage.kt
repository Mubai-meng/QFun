package me.yxp.qfun.ui.feature.config.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import me.yxp.qfun.conf.FontSizeConfig
import me.yxp.qfun.ui.designsystem.components.lists.ActionRow
import me.yxp.qfun.ui.designsystem.components.lists.InputRow
import me.yxp.qfun.ui.designsystem.components.lists.QFunSection
import me.yxp.qfun.ui.designsystem.components.lists.SwitchRow
import me.yxp.qfun.ui.designsystem.components.templates.ConfigPageScaffold
import me.yxp.qfun.utils.qq.AppRestartUtils
import kotlin.math.roundToInt

@Composable
fun FontSizeConfigPage(
    currentConfig: FontSizeConfig,
    onSave: (FontSizeConfig) -> Unit,
    onBack: () -> Unit
) {
    var fontPercent by remember(currentConfig) {
        mutableStateOf((currentConfig.fontScale * 100f).roundToInt().toString())
    }
    var layoutEnabled by remember(currentConfig) { mutableStateOf(currentConfig.layoutEnabled) }
    var layoutPercent by remember(currentConfig) {
        mutableStateOf((currentConfig.layoutScale * 100f).roundToInt().toString())
    }

    fun buildConfig() = FontSizeConfig(
        fontScale = (fontPercent.toFloatOrNull()?.div(100f) ?: 1.0f)
            .coerceIn(FontSizeConfig.FONT_MIN, FontSizeConfig.FONT_MAX),
        layoutEnabled = layoutEnabled,
        layoutScale = (layoutPercent.toFloatOrNull()?.div(100f) ?: 1.0f)
            .coerceIn(FontSizeConfig.LAYOUT_MIN, FontSizeConfig.LAYOUT_MAX)
    )

    ConfigPageScaffold(
        title = "全局显示",
        onBack = onBack,
        onSave = { onSave(buildConfig()) }
    ) {
        QFunSection(title = "字号大小") {
            InputRow(
                title = "文字倍率（百分比）",
                value = fontPercent,
                onValueChange = { input -> fontPercent = input.filter(Char::isDigit).take(3) },
                placeholder = "100",
                keyboardType = KeyboardType.Number
            )
            ActionRow(
                title = "关于这个倍率",
                description = "只改文字：${FontSizeConfig.FONT_MIN.times(100).roundToInt()}% ~ " +
                    "${FontSizeConfig.FONT_MAX.times(100).roundToInt()}%，" +
                    "控件高度、间距、图标位置都不会动",
                onClick = { fontPercent = "100" }
            )
        }

        QFunSection(title = "整体布局") {
            SwitchRow(
                title = "启用整体缩放",
                description = "控件、间距、图标一起等比缩放，文字也会跟着变大",
                checked = layoutEnabled,
                onCheckedChange = { layoutEnabled = it }
            )
            if (layoutEnabled) {
                InputRow(
                    title = "布局倍率（百分比）",
                    value = layoutPercent,
                    onValueChange = { input -> layoutPercent = input.filter(Char::isDigit).take(3) },
                    placeholder = "100",
                    keyboardType = KeyboardType.Number
                )
                ActionRow(
                    title = "最终文字大小",
                    description = "${fontPercent.ifEmpty { "100" }}% × " +
                        "${layoutPercent.ifEmpty { "100" }}% = " +
                        "${((fontPercent.toFloatOrNull() ?: 100f) * (layoutPercent.toFloatOrNull() ?: 100f) / 100f).roundToInt()}%",
                    onClick = { layoutPercent = "100" }
                )
            }
        }

        QFunSection(title = "应用") {
            ActionRow(
                title = "重启 QQ 立即生效",
                description = "字号与密度在界面渲染时计算，改动后需要重启宿主进程",
                onClick = {
                    onSave(buildConfig())
                    AppRestartUtils.restartApp(tipText = "正在应用显示设置...")
                }
            )
        }
    }
}
