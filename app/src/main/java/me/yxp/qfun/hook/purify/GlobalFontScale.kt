package me.yxp.qfun.hook.purify

import android.content.Context
import android.util.DisplayMetrics
import androidx.compose.runtime.Composable
import me.yxp.qfun.annotation.HookCategory
import me.yxp.qfun.annotation.HookItemAnnotation
import me.yxp.qfun.conf.FontSizeConfig
import me.yxp.qfun.hook.base.BaseClickableHookItem
import me.yxp.qfun.ui.pages.configs.FontSizePage
import me.yxp.qfun.utils.hook.getArgByType
import me.yxp.qfun.utils.hook.hookAfter
import me.yxp.qfun.utils.hook.hookReplace
import me.yxp.qfun.utils.log.LogUtils
import me.yxp.qfun.utils.qq.HostInfo
import me.yxp.qfun.utils.reflect.findFieldOrNull
import me.yxp.qfun.utils.reflect.findMethodOrNull
import me.yxp.qfun.utils.reflect.toClass
import kotlin.math.abs

/**
 * 全局显示：**字号**与**整体布局**两个独立维度，作用于整个 QQ。
 *
 * ## 宿主原有机制
 * QQ 官方的"字体大小"并不是改 fontScale，而是走 [FONT_MANAGER] 的 `setCustomDensity`：
 * 它以系统原始密度 `systemMetrics` 为基准，把 `density`、`scaledDensity`、`densityDpi`
 * **同时**乘以 `fontLevel / 16`。因为 density 也一起变，所有 dp 尺寸等比放大，
 * 于是表现为"字变大 + 界面整体被撑大"，这也是用户觉得布局被改坏的原因。
 *
 * 配套地，[DENSITY_MANAGER] 的 `adjustFontScale` 会把 `Configuration.fontScale`
 * 强制归 1（屏蔽系统字体缩放），所以 Compose 界面的 sp 也只能靠 density 放大。
 *
 * ## 本功能的做法
 * 在宿主办完 `setCustomDensity` 之后按自己的规则重算一遍，两个维度互不干扰：
 *
 * - 字号倍率只进 `scaledDensity` 与 `Configuration.fontScale`，`density` 不动
 *   → 文字变大，控件高度/间距/图标位置全都不变；
 * - 布局倍率同时进 `density` 与 `densityDpi`，`scaledDensity` 也跟着乘
 *   → 整个界面等比缩放（文字一起变大）。
 *
 * 三者始终满足 `scaledDensity == density × fontScale` 这个系统不变量，
 * 所以即使宿主再触发一次 `updateConfiguration` 重算，结果也不会跑偏。
 *
 * `adjustFontScale` 在我们确实要干预时才拦截（100% 且关闭布局缩放时放行），
 * 保证不开启功能时与宿主默认行为完全一致。
 */
@HookItemAnnotation(
    "全局显示",
    "字号与整体布局分开调节，作用于整个 QQ",
    HookCategory.OTHER
)
object GlobalFontScale : BaseClickableHookItem<FontSizeConfig>(FontSizeConfig.serializer()) {

    private const val FONT_MANAGER = "com.tencent.mobileqq.app.FontSettingManager"
    private const val DENSITY_MANAGER = "com.tencent.mobileqq.app.utils.GlobalDisplayMetricsManager"

    private const val FIELD_SYSTEM_METRICS = "systemMetrics"
    private const val FIELD_CUSTOM_METRICS = "customMetrics"
    private const val FIELD_QQ_METRICS = "sQQDisplayMetrics"

    override val defaultConfig = FontSizeConfig()

    override val isNeedRestart: Boolean = true

    override fun onInit(): Boolean {
        if (!HostInfo.isQQ) return false
        return runCatching { FONT_MANAGER.toClass }.isSuccess
    }

    override fun onHook() {
        val fontManager = runCatching { FONT_MANAGER.toClass }.getOrNull() ?: return

        // 官方字体档位的最终落地点。算完立刻按我们的规则重算。
        runCatching {
            fontManager.findMethodOrNull {
                name = "setCustomDensity"
                paramCount = 3
            }?.hookAfter(this) { param ->
                param.getArgByType<Context>()?.let(::applyTo)
            }
        }.onFailure { LogUtils.e(this, it) }

        // 宿主把系统 fontScale 归 1 的入口，只有我们确实要干预时才接管。
        runCatching {
            DENSITY_MANAGER.toClass.findMethodOrNull {
                name = "adjustFontScale"
                paramCount = 1
            }?.hookReplace(this) { chain ->
                if (isIntervening()) null else chain.proceed()
            }
        }.onFailure { LogUtils.e(this, it) }

        // 宿主的屏幕适配流程会先把密度还原再重新适配，可能覆盖掉上面设好的值。
        // 它在多窗口切换、Activity 复用等时机都会跑，这里补齐。
        runCatching {
            DENSITY_MANAGER.toClass.declaredMethods
                .filter { it.name == "adjustDisplayMetrics" }
                .forEach { method ->
                    method.hookAfter(this) { param ->
                        param.getArgByType<Context>()?.let(::applyTo)
                    }
                }
        }.onFailure { LogUtils.e(this, it) }

        // 宿主启动早期可能已经走过 setCustomDensity，这里主动补一次，
        // 避免模块加载晚于字体初始化导致本进程仍停留在官方密度上。
        runCatching { applyTo(HostInfo.hostContext) }.onFailure { LogUtils.e(this, it) }
    }

    private fun effectiveFontScale(): Float =
        config.fontScale.coerceIn(FontSizeConfig.FONT_MIN, FontSizeConfig.FONT_MAX)

    private fun effectiveLayoutScale(): Float =
        if (config.layoutEnabled) {
            config.layoutScale.coerceIn(FontSizeConfig.LAYOUT_MIN, FontSizeConfig.LAYOUT_MAX)
        } else {
            1.0f
        }

    /** 是否真的需要改写宿主密度；为 false 时完全放行宿主逻辑 */
    private fun isIntervening(): Boolean {
        if (!isEnable) return false
        return abs(effectiveFontScale() - 1.0f) >= 0.001f ||
                abs(effectiveLayoutScale() - 1.0f) >= 0.001f
    }

    private fun applyTo(context: Context) {
        if (!isIntervening()) return

        val base = baselineMetrics() ?: return
        if (base.density <= 0f || base.densityDpi <= 0) return

        val fontScale = effectiveFontScale()
        val layoutScale = effectiveLayoutScale()

        // 基准 scaledDensity 与 density 的比值即系统字号倍率（QQ 会把 fontScale 归 1，
        // 正常情况两者相等；不相等时保留系统字号，不无故吞掉）。
        val systemFontScale = base.scaledDensity / base.density

        val targetDensity = base.density * layoutScale
        val targetScaledDensity = base.scaledDensity * layoutScale * fontScale
        val targetDensityDpi = (base.densityDpi * layoutScale).toInt().coerceAtLeast(1)
        // Compose 的 sp = density × fontScale，要与原生 scaledDensity 对齐。
        val targetFontScale = systemFontScale * fontScale

        val resources = context.resources
        val metrics = resources.displayMetrics

        metrics.density = targetDensity
        metrics.scaledDensity = targetScaledDensity
        metrics.densityDpi = targetDensityDpi

        // 同步宿主的 customMetrics，否则 needToSet() 会持续返回 true，
        // 导致每次 getResources 都重复执行一次 updateConfiguration。
        customMetrics()?.let {
            it.density = targetDensity
            it.scaledDensity = targetScaledDensity
            it.densityDpi = targetDensityDpi
        }

        resources.configuration.fontScale = targetFontScale
    }

    /**
     * 系统原始密度快照。
     *
     * 只认宿主自己记录的基准：`FontSettingManager.systemMetrics` →
     * `GlobalDisplayMetricsManager.sQQDisplayMetrics`。
     *
     * 不能用"当前 DisplayMetrics"兜底 —— 它可能已经是官方字体档位缩放后的值，
     * 拿它当基准会把放大后的密度当成原始值，越调越大。
     */
    private fun baselineMetrics(): DisplayMetrics? {
        readStaticMetrics(FONT_MANAGER, FIELD_SYSTEM_METRICS)?.let { return it }
        return readStaticMetrics(DENSITY_MANAGER, FIELD_QQ_METRICS)
    }

    private fun customMetrics(): DisplayMetrics? =
        readStaticMetrics(FONT_MANAGER, FIELD_CUSTOM_METRICS)

    private fun readStaticMetrics(className: String, fieldName: String): DisplayMetrics? = runCatching {
        val clazz = className.toClass
        val field = clazz.findFieldOrNull { name = fieldName } ?: return null
        field.isAccessible = true
        (field.get(null) as? DisplayMetrics)?.takeIf { it.density > 0f }
    }.getOrNull()

    @Composable
    override fun ConfigContent(onDismiss: () -> Unit) {
        FontSizePage(config, ::updateConfig, onDismiss)
    }
}
