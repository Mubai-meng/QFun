package me.yxp.qfun.ui.feature.config.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import me.yxp.qfun.conf.ScanAccountConfig
import me.yxp.qfun.ui.designsystem.components.lists.QFunSection
import me.yxp.qfun.ui.designsystem.components.lists.SettingRow
import me.yxp.qfun.ui.designsystem.components.lists.SwitchRow
import me.yxp.qfun.ui.designsystem.components.templates.ConfigPageScaffold

@Composable
fun ScanAccountConfigPage(
    currentConfig: ScanAccountConfig,
    onSave: (ScanAccountConfig) -> Unit,
    onBack: () -> Unit
) {
    var offerReturn by remember(currentConfig) { mutableStateOf(currentConfig.autoReturn) }
    var autoLaunch by remember(currentConfig) { mutableStateOf(currentConfig.autoLaunchScanner) }

    ConfigPageScaffold(
        title = "扫码选账号",
        onBack = onBack,
        onSave = {
            onSave(
                currentConfig.copy(
                    autoReturn = offerReturn,
                    autoLaunchScanner = autoLaunch
                )
            )
        }
    ) {
        QFunSection(title = "怎么用") {
            SettingRow(
                title = "点击右上角＋ → 扫一扫时选择",
                subtitle = "扫码页面打开前先选账号：当前账号直接继续；其它账号先完成切换，" +
                    "确认登录状态就绪后再打开扫一扫。取消选择则不打开扫码页面"
            )
            SettingRow(
                title = "保留原生扫码流程",
                subtitle = "恢复原始扫码来源和参数，授权页不再补问账号；" +
                    "扫码和确认登录均由 QQ 原生流程处理"
            )
        }
        QFunSection(title = "切回原账号") {
            SwitchRow(
                title = "手机确认后提示切回",
                description = "手机端授权成功后，先检查电脑端是否已登录。" +
                    "点击「电脑端已登录，切回」才切回原账号；关闭此项则保持目标账号",
                checked = offerReturn,
                onCheckedChange = { offerReturn = it }
            )
            SettingRow(
                title = "电脑端结果需要确认",
                subtitle = "手机端成功回调不代表电脑端已经完成登录，不再根据固定延时自动切回"
            )
        }
        QFunSection(title = "实际切号之后") {
            SwitchRow(
                title = "自动打开扫一扫",
                description = "目标账号登录状态就绪后恢复扫码请求；关闭则手动点击扫一扫继续",
                checked = autoLaunch,
                onCheckedChange = { autoLaunch = it }
            )
            SettingRow(
                title = "切换方式由 QQ 决定",
                subtitle = "QQ 可能直接切换账号，也可能重启进程。普通扫一扫可继续恢复；" +
                    "如果原入口需要回传扫码结果且接收页面已销毁，需要从原入口重新打开"
            )
        }
    }
}
