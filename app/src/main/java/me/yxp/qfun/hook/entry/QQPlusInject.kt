package me.yxp.qfun.hook.entry

import me.yxp.qfun.annotation.HookItemAnnotation
import me.yxp.qfun.hook.base.BaseApiHookItem
import me.yxp.qfun.hook.base.Listener

@HookItemAnnotation("QQ加号入口")
object QQPlusInject : BaseApiHookItem<Listener>() {

    @Suppress("UNCHECKED_CAST")
    override fun loadHook() {
        // 原缓存清理菜单项已按用户要求移除，不再注入任何自定义项
    }
}
