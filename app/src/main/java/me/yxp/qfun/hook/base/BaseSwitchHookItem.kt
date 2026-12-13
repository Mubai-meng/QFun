package me.yxp.qfun.hook.base

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import androidx.core.content.edit
import me.yxp.qfun.annotation.HookCategory
import me.yxp.qfun.utils.log.LogUtils
import me.yxp.qfun.utils.qq.HostInfo
import me.yxp.qfun.utils.qq.QQCurrentEnv
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

@Suppress("DEPRECATION")
abstract class BaseSwitchHookItem(private val defaultEnable: Boolean = false) : BaseHookItem() {

    val tag: String get() = annotation?.tag ?: "Unknown"
    val desc: String get() {
        val originalDesc = annotation?.desc ?: ""
        return if (isNeedRestart) "$originalDesc，重启生效" else originalDesc
    }
    val category: String get() = annotation?.category ?: HookCategory.OTHER

    override var isEnable: Boolean by BooleanPreference(name, defaultEnable)
    var isAvailable: Boolean = false

    open val isNeedRestart: Boolean = false

    fun init() {
        // 非目标进程不做 DexKit / 反射解析：解析结果在该进程没有用处，
        // 缓存未命中时还会刷出一整屏误导性堆栈（例如 MSF 进程）。
        if (annotation != null && !isInTargetProcess()) return
        try {
            isAvailable = onInit()
            if (isAvailable) {
                if (this is BaseClickableHookItem<*>) initData()
                onHook()
            }
        } catch (t: Throwable) {
            if (t is ClassNotFoundException || t is NoSuchMethodException) {
                LogUtils.w(this, "跳过：DexKit 缓存未命中（${t.message}），可在模块设置中重新查找")
            } else {
                LogUtils.e(this, t)
            }
            isAvailable = false
        }
    }

    protected open fun onInit(): Boolean = true

    protected open fun onHook() {}

    class BooleanPreference(private val key: String, private val default: Boolean) :
        ReadWriteProperty<Any, Boolean> {

        @Volatile
        private var cached: Boolean = default

        @Volatile
        private var cachedAt: Long = 0L

        @Volatile
        private var loaded: Boolean = false

        // hookBefore/hookAfter 在 onDraw、滑动等热路径上每秒会读到几十次，
        // 每次都走 SharedPreferences 会造成明显的主线程开销；这里按秒级窗口缓存，
        // 写入侧（模块设置开关）会立刻刷新缓存，因此在同一进程内不存在可感知的延迟。
        override fun getValue(thisRef: Any, property: KProperty<*>): Boolean {
            val now = SystemClock.elapsedRealtime()
            if (loaded && now - cachedAt < CACHE_TTL_MS) return cached
            val value = runCatching { prefs.getBoolean(key, default) }.getOrDefault(cached)
            cached = value
            cachedAt = SystemClock.elapsedRealtime()
            loaded = true
            return value
        }

        override fun setValue(thisRef: Any, property: KProperty<*>, value: Boolean) {
            cached = value
            cachedAt = SystemClock.elapsedRealtime()
            loaded = true
            prefs.edit { putBoolean(key, value) }
        }
    }

    companion object {
        private const val CACHE_TTL_MS = 1_000L

        @Volatile
        private var prefsUin: String? = null

        @Volatile
        private var prefsInstance: SharedPreferences? = null

        /** 复用同一份 SharedPreferences 实例，避免每次读取都重新拼接 uin 与打开文件。 */
        val prefs: SharedPreferences
            get() {
                val uin = QQCurrentEnv.currentUin
                val existing = prefsInstance
                if (existing != null && prefsUin == uin) return existing
                val created = HostInfo.hostContext.getSharedPreferences(
                    "QFun_Config_$uin",
                    Context.MODE_MULTI_PROCESS
                )
                prefsUin = uin
                prefsInstance = created
                return created
            }

    }

}