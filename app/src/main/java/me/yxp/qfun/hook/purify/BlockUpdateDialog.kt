package me.yxp.qfun.hook.purify

import android.os.Message
import me.yxp.qfun.annotation.HookCategory
import me.yxp.qfun.annotation.HookItemAnnotation
import me.yxp.qfun.hook.base.BaseSwitchHookItem
import me.yxp.qfun.utils.hook.doNothing
import me.yxp.qfun.utils.log.LogUtils
import me.yxp.qfun.utils.qq.HostInfo
import me.yxp.qfun.utils.reflect.findMethod
import me.yxp.qfun.utils.reflect.toClass

/**
 * 屏蔽自动更新弹窗。
 *
 * 只在“自动弹出更新提示”的入口拦截，不改写宿主按账号保存的更新计数/下载状态，
 * 因此切换账号、重复切回同一账号时拦截都会持续生效，也不会累积触发：
 * - 首页升级部件创建 Web 更新提示弹窗：`u.e9(Message)`
 * - 升级控制器自动拉起原生更新弹窗：`l.w(Z)`（后台检查、自动下载后展示都汇总到这里）
 * - 配置处理里的应用宝自动更新：`ConfigHandler.N2(UpgradeDetailWrapper)`
 *
 * 手动“检查更新”由设置页 `AboutFragment` 直接打开 `UpgradeDetailActivity`（个别状态直接启动
 * `UpgradeActivity`），不经过上述三个自动入口，保持原样。
 */
@HookItemAnnotation(
    "屏蔽更新弹窗",
    "屏蔽自动弹出的版本更新提示弹窗，不影响手动检查更新",
    HookCategory.PURIFY
)
object BlockUpdateDialog : BaseSwitchHookItem(defaultEnable = true) {

    override fun onInit() = HostInfo.isQQ

    override fun onHook() {
        // 首页升级部件创建 UpgradeTipsDialog 的唯一入口（收到升级配置消息时触发）
        install("首页更新提示弹窗创建入口") {
            "com.tencent.mobileqq.activity.home.chats.biz.u".toClass
                .findMethod {
                    name = "e9"
                    paramCount = 1
                    paramTypes(Message::class.java)
                    returnType = void
                }
                .doNothing(this)
        }

        // 升级控制器自动展示 UpgradeActivity 的入口：后台检查/自动下载/自动提示都走这里
        install("自动更新对话框启动入口") {
            "com.tencent.mobileqq.upgrade.l".toClass
                .findMethod {
                    name = "w"
                    paramCount = 1
                    paramTypes(boolean)
                    returnType = void
                }
                .doNothing(this)
        }

        // 配置处理中拉起应用宝自动更新（以及后续延迟弹窗）的入口
        install("应用宝自动更新入口") {
            val wrapperClass = "com.tencent.mobileqq.upgrade.UpgradeDetailWrapper".toClass
            "com.tencent.mobileqq.app.ConfigHandler".toClass
                .findMethod {
                    name = "N2"
                    paramCount = 1
                    paramTypes(wrapperClass)
                    returnType = void
                }
                .doNothing(this)
        }
    }

    private inline fun install(source: String, block: () -> Unit) {
        runCatching(block).onFailure {
            LogUtils.w(this, "跳过 $source：${it.message}")
        }
    }
}
