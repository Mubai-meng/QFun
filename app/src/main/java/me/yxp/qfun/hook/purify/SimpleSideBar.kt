package me.yxp.qfun.hook.purify

import androidx.compose.runtime.Composable
import me.yxp.qfun.annotation.HookCategory
import me.yxp.qfun.annotation.HookItemAnnotation
import me.yxp.qfun.conf.SideBarConfig
import me.yxp.qfun.hook.base.BaseClickableHookItem
import me.yxp.qfun.ui.pages.configs.SideBarPage
import me.yxp.qfun.utils.hook.hookAfter
import me.yxp.qfun.utils.qq.HostInfo
import me.yxp.qfun.utils.reflect.findMethodOrNull
import me.yxp.qfun.utils.reflect.toClass
import java.lang.reflect.Array as JArray
import java.lang.reflect.Method

/**
 * 侧边栏（抽屉）入口精简。
 *
 * 宿主在 [CONFIG_CLASS] 中硬编码了一份菜单配置，`a()` 直接返回该
 * `QQSettingMeBizBean[]`，菜单面板 Part 会遍历这个数组逐个 inflate 条目。
 * 因此在数据源头过滤即可，不用关心条目何时重建、红点何时刷新。
 */
@HookItemAnnotation(
    "精简侧边栏",
    "隐藏抽屉里不需要的入口，仅保留勾选项",
    HookCategory.PURIFY
)
object SimpleSideBar : BaseClickableHookItem<SideBarConfig>(SideBarConfig.serializer()) {

    private const val CONFIG_CLASS = "com.tencent.mobileqq.activity.qqsettingme.config.a"
    private const val BEAN_CLASS = "com.tencent.mobileqq.activity.qqsettingme.config.QQSettingMeBizBean"

    override val defaultConfig = SideBarConfig()

    private var menuArray: Method? = null
    private var beanClass: Class<*>? = null

    override fun onInit(): Boolean {
        if (!HostInfo.isQQ) return false

        val bean = runCatching { BEAN_CLASS.toClass }.getOrNull() ?: return false
        val config = runCatching { CONFIG_CLASS.toClass }.getOrNull() ?: return false
        val arrayType = JArray.newInstance(bean, 0).javaClass

        menuArray = config.findMethodOrNull {
            paramCount = 0
            returnType = arrayType
        }
        beanClass = bean

        return menuArray != null && super.onInit()
    }

    override fun onHook() {
        menuArray?.hookAfter(this) { param ->
            val items = param.result as? Array<*> ?: return@hookAfter
            val keep = config.visibleIds
            if (keep.isEmpty() || items.isEmpty()) return@hookAfter

            val kept = items.filter { item ->
                val id = pluginIdOf(item)
                // 识别不到 id 的条目一律保留，避免宿主调整后误删
                id == null || keep.contains(id)
            }
            if (kept.isEmpty() || kept.size == items.size) return@hookAfter

            val type = beanClass ?: return@hookAfter
            val filtered = JArray.newInstance(type, kept.size)
            kept.forEachIndexed { index, item -> JArray.set(filtered, index, item) }
            param.result = filtered
        }
    }

    /**
     * 宿主 bean 的字段与方法名均被混淆，但 pluginId 以 `d_` 开头且由无参 getter 返回；
     * 按返回值特征取值，可避开混淆名变化。
     */
    private fun pluginIdOf(bean: Any?): String? {
        if (bean == null) return null
        return bean.javaClass.methods
            .asSequence()
            .filter { it.parameterCount == 0 && it.returnType == String::class.java }
            .mapNotNull { method -> runCatching { method.invoke(bean) as? String }.getOrNull() }
            .firstOrNull { it.startsWith("d_") }
    }

    @Composable
    override fun ConfigContent(onDismiss: () -> Unit) {
        SideBarPage(config, ::updateConfig, onDismiss)
    }
}
