package me.yxp.qfun.conf

import kotlinx.serialization.Serializable

/**
 * 扫码选账号的配置。
 *
 * [askInScanner] 控制打开扫一扫后是否先问一句"用哪个账号扫"；
 * [autoReturn] 为 true 时，QQ 登录码切号确认登录后会自动切回原账号；
 * [returnDelayMs] 是点击"确认登录"之后等待多久再切号 ——
 * 需要给宿主的 closeCode 请求留出上行时间，太短会把登录请求掐断。
 */
@Serializable
data class ScanAccountConfig(
    val askInScanner: Boolean = true,
    val autoReturn: Boolean = true,
    val returnDelayMs: Int = 500,
    val autoLaunchScanner: Boolean = true
) {
    companion object {
        const val DELAY_MIN = 200
        const val DELAY_MAX = 5000
    }
}
