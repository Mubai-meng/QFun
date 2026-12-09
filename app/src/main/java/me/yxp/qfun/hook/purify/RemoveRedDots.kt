package me.yxp.qfun.hook.purify

import android.graphics.Canvas
import androidx.compose.runtime.Composable
import me.yxp.qfun.annotation.HookCategory
import me.yxp.qfun.annotation.HookItemAnnotation
import me.yxp.qfun.conf.RedDotConfig
import me.yxp.qfun.hook.base.BaseClickableHookItem
import me.yxp.qfun.ui.pages.configs.RedDotPage
import me.yxp.qfun.utils.hook.doNothing
import me.yxp.qfun.utils.hook.returnConstant
import me.yxp.qfun.utils.log.LogUtils
import me.yxp.qfun.utils.qq.HostInfo
import me.yxp.qfun.utils.reflect.Visibility
import me.yxp.qfun.utils.reflect.findMethodOrNull
import me.yxp.qfun.utils.reflect.toClass

/**
 * 红点净化。
 *
 * 宿主里的红点分散在多套渲染器上，这里按“绘制入口”统一处理，不去改动红点的数据来源，
 * 避免影响消息已读、运营位下发等业务逻辑：
 *
 * - 天枢红点：`tianshu.ui.RedTouch` 只解析传入的 AppInfo，拦掉解析即不再产生红点视图
 * - 文本红点：`redtouch.RedTouchTextView` 在 onDraw 里额外画一个红点，只拦它自己的绘制方法，
 *   文字仍由父类 onDraw 正常绘制
 * - 导航角标：`quibadge.QUIBadge` 的绘制方法全部跳过，控件本身尺寸与占位不变
 */
@HookItemAnnotation(
    "去除各种红点",
    "隐藏底部导航角标、侧边栏与列表项上的红点",
    HookCategory.PURIFY
)
object RemoveRedDots : BaseClickableHookItem<RedDotConfig>(RedDotConfig.serializer()) {

    private const val RED_TOUCH = "com.tencent.mobileqq.tianshu.ui.RedTouch"
    private const val RED_TOUCH_TEXT_VIEW = "com.tencent.mobileqq.redtouch.RedTouchTextView"
    private const val QUI_BADGE = "com.tencent.mobileqq.quibadge.QUIBadge"
    private const val APP_INFO = "com.tencent.mobileqq.tianshu.pb.BusinessInfoCheckUpdate\$AppInfo"
    private const val RED_TYPE_INFO = "com.tencent.mobileqq.tianshu.pb.BusinessInfoCheckUpdate\$RedTypeInfo"

    override val defaultConfig = RedDotConfig()

    override fun onInit() = HostInfo.isQQ

    override fun onHook() {
        if (config.redTouch) muteRedTouch()
        if (config.redTouchTextView) muteRedTouchTextView()
        if (config.tabBadge) muteQuiBadge()
    }

    private fun muteRedTouch() {
        val redTouch = runCatching { RED_TOUCH.toClass }.getOrNull() ?: return
        val appInfo = runCatching { APP_INFO.toClass }.getOrNull() ?: return

        runCatching {
            redTouch.findMethodOrNull {
                name = "parseRedTouch"
                paramCount = 1
                paramTypes(appInfo)
            }?.doNothing(this)
        }.onFailure { LogUtils.e(this, it) }

        runCatching {
            redTouch.findMethodOrNull {
                name = "hasRedTouch"
                paramCount = 0
                returnType = boolean
            }?.returnConstant(this, false)
        }.onFailure { LogUtils.e(this, it) }

        // 部分入口不走 AppInfo，而是直接下发 RedTypeInfo
        val redTypeInfo = runCatching { RED_TYPE_INFO.toClass }.getOrNull() ?: return
        runCatching {
            redTouch.findMethodOrNull {
                name = "parseRedTouch"
                paramCount = 1
                paramTypes(redTypeInfo)
            }?.doNothing(this)
        }.onFailure { LogUtils.e(this, it) }

        runCatching {
            redTouch.findMethodOrNull {
                name = "addRedTouch"
                paramCount = 1
                paramTypes(redTypeInfo)
            }?.returnConstant(this, false)
        }.onFailure { LogUtils.e(this, it) }
    }

    /**
     * `RedTouchTextView` 的红点在 onDraw 里由私有方法单独绘制（仅一个 Canvas 参数），
     * 跳过它即可保留文字、去掉红点。
     */
    private fun muteRedTouchTextView() {
        val textView = runCatching { RED_TOUCH_TEXT_VIEW.toClass }.getOrNull() ?: return

        runCatching {
            textView.findMethodOrNull {
                returnType = void
                paramCount = 1
                paramTypes(Canvas::class.java)
                visibility = Visibility.PRIVATE
            }?.doNothing(this)
        }.onFailure { LogUtils.e(this, it) }
    }

    private fun muteQuiBadge() {
        val badge = runCatching { QUI_BADGE.toClass }.getOrNull() ?: return

        listOf("drawIconAndText", "drawIcon", "drawText", "drawDot").forEach { methodName ->
            runCatching {
                badge.findMethodOrNull {
                    name = methodName
                    returnType = void
                    paramCount = 1
                    paramTypes(Canvas::class.java)
                }?.doNothing(this)
            }.onFailure { LogUtils.e(this, it) }
        }

        runCatching {
            badge.findMethodOrNull {
                name = "drawBackground"
                returnType = void
                paramCount = 5
            }?.doNothing(this)
        }.onFailure { LogUtils.e(this, it) }
    }

    @Composable
    override fun ConfigContent(onDismiss: () -> Unit) {
        RedDotPage(config, ::updateConfig, onDismiss)
    }
}
