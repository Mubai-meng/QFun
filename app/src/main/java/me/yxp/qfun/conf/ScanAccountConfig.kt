package me.yxp.qfun.conf

import kotlinx.serialization.Serializable

/**
 * 扫码请求发出前选择账号。
 * [autoReturn] 表示手机授权成功后提供切回提示，只有用户确认电脑端已登录才切回。
 * [askInScanner]、[returnDelayMs] 保留以兼容旧配置，不再控制弹窗时机或定时切回。
 */
@Serializable
data class ScanAccountConfig(
    val askInScanner: Boolean = true,
    val autoReturn: Boolean = true,
    val returnDelayMs: Int = DEFAULT_DELAY_MS,
    val autoLaunchScanner: Boolean = true
) {
    /** Legacy configuration value; no timer uses it to switch accounts. */
    val effectiveReturnDelayMs: Int
        get() = if (returnDelayMs < DELAY_MIN) DEFAULT_DELAY_MS
        else returnDelayMs.coerceAtMost(DELAY_MAX)

    companion object {
        const val DELAY_MIN = 3000
        const val DELAY_MAX = 60000
        const val DEFAULT_DELAY_MS = 8000
    }
}
