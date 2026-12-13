package me.yxp.qfun.ui.pages.configs

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import me.yxp.qfun.conf.ScanAccountConfig
import me.yxp.qfun.ui.components.listitems.ActionItem
import me.yxp.qfun.ui.components.listitems.PreferenceSection
import me.yxp.qfun.ui.components.listitems.SwitchItem
import me.yxp.qfun.ui.components.scaffold.ConfigPageScaffold

@Composable
fun ScanAccountPage(
    currentConfig: ScanAccountConfig,
    onSave: (ScanAccountConfig) -> Unit,
    onDismiss: () -> Unit
) {
    var offerReturn by remember(currentConfig) { mutableStateOf(currentConfig.autoReturn) }
    var autoLaunch by remember(currentConfig) { mutableStateOf(currentConfig.autoLaunchScanner) }

    ConfigPageScaffold(
        title = "扫码选账号",
        configData = currentConfig.copy(autoReturn = offerReturn, autoLaunchScanner = autoLaunch),
        onSave = onSave,
        onDismiss = onDismiss
    ) {
        PreferenceSection(title = "怎么用") {
            ActionItem(
                title = "点击右上角＋ → 扫一扫时选择",
                description = "扫码页面打开前先选账号：当前账号直接继续；其它账号先完成切换，" +
                    "确认登录状态就绪后再打开扫一扫。取消选择则不打开扫码页面",
                onClick = {}
            )
            ActionItem(
                title = "保留原生扫码流程",
                description = "恢复原始扫码来源和参数，授权页不再补问账号；" +
                    "扫码和确认登录均由 QQ 原生流程处理",
                onClick = {}
            )
        }
        PreferenceSection(title = "切回原账号") {
            SwitchItem(
                title = "手机确认后提示切回",
                description = "手机端授权成功后，先检查电脑端是否已登录。" +
                    "点击「电脑端已登录，切回」才切回原账号；关闭此项则保持目标账号",
                checked = offerReturn,
                onCheckedChange = { offerReturn = it }
            )
            ActionItem(
                title = "电脑端结果需要确认",
                description = "手机端成功回调不代表电脑端已经完成登录，不再根据固定延时自动切回",
                onClick = {}
            )
        }
        PreferenceSection(title = "实际切号之后") {
            SwitchItem(
                title = "自动打开扫一扫",
                description = "目标账号登录状态就绪后恢复扫码请求；关闭则手动点击扫一扫继续",
                checked = autoLaunch,
                onCheckedChange = { autoLaunch = it }
            )
            ActionItem(
                title = "切换方式由 QQ 决定",
                description = "QQ 可能直接切换账号，也可能重启进程。普通扫一扫可继续恢复；" +
                    "如果原入口需要回传扫码结果且接收页面已销毁，需要从原入口重新打开",
                onClick = {}
            )
        }
    }
}
