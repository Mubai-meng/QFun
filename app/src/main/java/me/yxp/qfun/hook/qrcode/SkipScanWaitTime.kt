package me.yxp.qfun.hook.qrcode

import android.app.Activity
import android.os.CountDownTimer
import com.tencent.biz.qrcode.activity.QRLoginAuthActivity
import com.tencent.biz.qui.quibutton.QUIButton
import me.yxp.qfun.annotation.HookCategory
import me.yxp.qfun.annotation.HookItemAnnotation
import me.yxp.qfun.common.ModuleScope
import me.yxp.qfun.hook.base.BaseSwitchHookItem
import me.yxp.qfun.utils.hook.hookAfter
import me.yxp.qfun.utils.log.LogUtils
import me.yxp.qfun.utils.reflect.findMethodOrNull
import me.yxp.qfun.utils.reflect.getObjectByTypeOrNull

/**
 * 跳过 **QQ 登录码** 确认页的 5 秒倒计时。
 *
 * ## 适用范围（重要）
 * 只对 `QRLoginAuthActivity` 生效 —— 也就是扫电脑 QQ 登录二维码后那个
 * "确认登录(3s)" 的倒计时按钮。
 *
 * 扫**游戏码 / 第三方 App 授权码**进的是 `QuickLoginAuthorityActivity`
 * （`com.tencent.open.agent`），那个页面**本来就没有倒计时**：`onCreate` 只调
 * `login()` → `checkTicketValid`，确认按钮始终可点。所以这个开关在游戏码场景
 * 不会产生任何可见变化，不是坏了。
 *
 * ## 宿主实现（QQ 9.1.25，dexsql 反汇编确认）
 * `QRLoginAuthActivity.y3(String)` 是确认页"开始等待"的入口：
 *
 * ```
 * J.setType(1)                 // J 是页面上唯一的 QUIButton
 * J.setEnabled(false)          // 禁用 5 秒
 * new QRLoginAuthActivity$a(activity, 5000, 1000, 原始文案).start()
 * ```
 *
 * 倒计时子类里：
 * - `onTick` **只改文案**（"确认登录(3s)"），不动 enabled
 * - `onFinish` 才 `setType(0)` + `setEnabled(true)` + `setText(原始文案)`
 *
 * ## 旧的实现为什么无效
 * 旧代码在 `doOnCreate` 之后 100ms 就去把按钮 enabled 置 true。但 `y3()` 是在
 * 二维码解析（网络往返）之后才调用的，远晚于 100ms —— 设置完立刻被 `y3()`
 * 重新禁用，等于没做。这也是"偶尔能点、多数时候要等"的由来。
 *
 * ## 现在的做法
 * 直接对 `CountDownTimer.start()` 下手：确认页自己的倒计时一启动就 cancel 并手动
 * `onFinish()`，等价于"5 秒瞬间走完"。判据用 `enclosingClass` 而不是倒计时内部类
 * 的混淆名（`QRLoginAuthActivity$a`），宿主改版改名也不受影响。
 */
@HookItemAnnotation(
    "跳过扫码确认等待时间",
    "仅 QQ 登录码：确认页一出现即可点击，无需等 5 秒；游戏码页面本身没有倒计时",
    HookCategory.OTHER
)
object SkipScanWaitTime : BaseSwitchHookItem() {

    override fun onHook() {
        hookCountdown()
        hookButtonFallback()
    }

    private fun hookCountdown() {
        try {
            CountDownTimer::class.java
                .getDeclaredMethod("start")
                .hookAfter(this) { param ->
                    val timer = param.thisObject as? CountDownTimer ?: return@hookAfter
                    // 只处理确认登录页自己的倒计时，别碰系统的其它 CountDownTimer
                    if (timer.javaClass.enclosingClass != QRLoginAuthActivity::class.java) return@hookAfter

                    runCatching {
                        timer.cancel()
                        timer.onFinish()
                    }.onFailure { LogUtils.e(this, it) }
                }
        } catch (t: Throwable) {
            LogUtils.e(this, t)
        }
    }

    /**
     * 兜底：`onFinish()` 内部会先判断按钮可见性，极早期可能直接跳过而不恢复按钮。
     * 页面创建完成后再补一次，保证按钮一定可点。
     */
    private fun hookButtonFallback() {
        val method = QRLoginAuthActivity::class.java.findMethodOrNull {
            name = "doOnCreate"
            paramCount = 1
        }
        if (method == null) {
            LogUtils.e(this, IllegalStateException("QRLoginAuthActivity.doOnCreate 未找到"))
            return
        }

        try {
            method.hookAfter(this) { param ->
                val activity = param.thisObject as? Activity ?: return@hookAfter
                ModuleScope.launchMainDelayed(600L) {
                    runCatching {
                        val button = activity.getObjectByTypeOrNull<QUIButton>() ?: return@runCatching
                        if (!button.isEnabled) {
                            button.isEnabled = true
                            button.setType(0)
                        }
                    }.onFailure { LogUtils.e("SkipScanWaitTime", it) }
                }
            }
        } catch (t: Throwable) {
            LogUtils.e(this, t)
        }
    }
}
