package me.yxp.qfun.hook.qrcode

import android.os.CountDownTimer
import android.util.Log
import com.tencent.biz.qrcode.activity.QRLoginAuthActivity
import me.yxp.qfun.annotation.HookCategory
import me.yxp.qfun.annotation.HookItemAnnotation
import me.yxp.qfun.hook.base.BaseSwitchHookItem
import me.yxp.qfun.utils.hook.hookAfter
import me.yxp.qfun.utils.log.LogUtils

/**
 * QRLoginAuthActivity is also used by some game codes. Complete only its actual
 * CountDownTimer, letting the native onFinish restore the button and label.
 * Do not enable buttons during network loading or error states.
 */
@HookItemAnnotation(
    "跳过扫码确认等待时间",
    "跳过 QR 登录授权页的确认倒计时，包含使用该页面的游戏码；保留网络加载状态",
    HookCategory.OTHER
)
object SkipScanWaitTime : BaseSwitchHookItem() {
    override fun onHook() {
        runCatching {
            CountDownTimer::class.java.getDeclaredMethod("start").hookAfter(this) { param ->
                val timer = param.thisObject as? CountDownTimer ?: return@hookAfter
                if (timer.javaClass.enclosingClass != QRLoginAuthActivity::class.java) return@hookAfter
                runCatching {
                    timer.cancel()
                    timer.onFinish()
                    Log.i("QFun-Scan", "已结束 QRLoginAuthActivity 确认倒计时")
                }.onFailure { LogUtils.e(this, it) }
            }
        }.onFailure { LogUtils.e(this, it) }
    }
}
