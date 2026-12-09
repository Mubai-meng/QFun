package me.yxp.qfun.ui.pages.configs

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import me.yxp.qfun.conf.ScanAccountConfig
import me.yxp.qfun.ui.components.listitems.ActionItem
import me.yxp.qfun.ui.components.listitems.InputItem
import me.yxp.qfun.ui.components.listitems.PreferenceSection
import me.yxp.qfun.ui.components.listitems.SwitchItem
import me.yxp.qfun.ui.components.scaffold.ConfigPageScaffold

@Composable
fun ScanAccountPage(
    currentConfig: ScanAccountConfig,
    onSave: (ScanAccountConfig) -> Unit,
    onDismiss: () -> Unit
) {
    var askInScanner by remember(currentConfig) { mutableStateOf(currentConfig.askInScanner) }
    var autoReturn by remember(currentConfig) { mutableStateOf(currentConfig.autoReturn) }
    var delayText by remember(currentConfig) {
        mutableStateOf(currentConfig.returnDelayMs.toString())
    }
    var autoLaunch by remember(currentConfig) {
        mutableStateOf(currentConfig.autoLaunchScanner)
    }

    fun buildConfig() = ScanAccountConfig(
        askInScanner = askInScanner,
        autoReturn = autoReturn,
        returnDelayMs = (delayText.toIntOrNull() ?: 500)
            .coerceIn(ScanAccountConfig.DELAY_MIN, ScanAccountConfig.DELAY_MAX),
        autoLaunchScanner = autoLaunch
    )

    ConfigPageScaffold(
        title = "扫码选账号",
        configData = buildConfig(),
        onSave = onSave,
        onDismiss = onDismiss
    ) {
        PreferenceSection(title = "怎么用") {
            SwitchItem(
                title = "打开扫一扫时询问账号",
                description = "点扫一扫后先问「用哪个账号扫」，选好再扫；关掉则始终用当前账号",
                checked = askInScanner,
                onCheckedChange = { askInScanner = it }
            )
            ActionItem(
                title = "游戏码：无需切号",
                description = "扫电脑上的游戏登录码时，直接换成你选的账号授权，" +
                        "QQ 主账号不变、不重启、不需要扫第二次",
                onClick = {}
            )
            ActionItem(
                title = "QQ 登录码：需要切号",
                description = "这类码确认的是当前登录账号本身，只能切过去再扫一次；" +
                        "切号后会自动打开扫一扫，确认登录后再自动切回来",
                onClick = {}
            )
        }

        PreferenceSection(title = "切回原账号（仅 QQ 登录码）") {
            SwitchItem(
                title = "确认登录后自动切回",
                description = "在确认登录页点「确认登录」之后，自动切回刚才用的账号",
                checked = autoReturn,
                onCheckedChange = { autoReturn = it }
            )
            if (autoReturn) {
                InputItem(
                    title = "切回延迟（毫秒）",
                    value = delayText,
                    onValueChange = { input -> delayText = input.filter { it.isDigit() }.take(4) },
                    placeholder = "500",
                    keyboardType = KeyboardType.Number
                )
                ActionItem(
                    title = "关于延迟",
                    description = "${ScanAccountConfig.DELAY_MIN} ~ ${ScanAccountConfig.DELAY_MAX} 毫秒。" +
                            "确认登录要先把结果传回电脑，切太早会掐断请求导致电脑登录失败",
                    onClick = { delayText = "500" }
                )
            }
        }

        PreferenceSection(title = "切号之后（仅 QQ 登录码）") {
            SwitchItem(
                title = "自动打开扫一扫",
                description = "切换完成后直接进扫码界面，不用再点一次；关掉则需要手动打开",
                checked = autoLaunch,
                onCheckedChange = { autoLaunch = it }
            )
            ActionItem(
                title = "注意",
                description = "切换账号会让 QQ 重启一次，这是宿主自身机制，无法避免",
                onClick = {}
            )
        }
    }
}
