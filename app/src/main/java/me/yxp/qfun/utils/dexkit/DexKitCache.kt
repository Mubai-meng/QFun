package me.yxp.qfun.utils.dexkit

import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import me.yxp.qfun.BuildConfig
import me.yxp.qfun.utils.io.ObjectStore
import me.yxp.qfun.utils.log.LogUtils
import me.yxp.qfun.utils.qq.HostInfo
import me.yxp.qfun.utils.reflect.ClassUtils
import org.luckypray.dexkit.wrap.DexClass
import org.luckypray.dexkit.wrap.DexMethod
import java.io.File
import java.lang.reflect.Method

object DexKitCache {

    private const val TAG = "DexKitCache"

    var cacheMap = mutableMapOf<String, String>()

    private val mapSerializer = MapSerializer(String.serializer(), String.serializer())

    private val missedKeys = mutableSetOf<String>()

    val cacheFile by lazy {
        File(
            "${HostInfo.moduleDataPath}/global/dexkit",
            "CacheMap_${HostInfo.versionCode}_${BuildConfig.VERSION_CODE}"
        )
    }

    fun initCache(): Boolean {
        // 早期启动的进程可能还读不到宿主版本号，此时文件名会落到别的缓存文件上，
        // 命中一份缺少新键的旧缓存，表现为莫名其妙的 ClassNotFoundException。
        if (HostInfo.versionCode <= 0) {
            LogUtils.w(TAG, "宿主版本号未就绪（versionCode=${HostInfo.versionCode}），本次不加载 DexKit 缓存")
            return false
        }
        cacheMap = ObjectStore.load(cacheFile, mapSerializer)?.toMutableMap() ?: return false
        return true
    }

    fun saveCache() = ObjectStore.save(cacheFile, cacheMap.toMap(), mapSerializer)

    fun getClass(key: String): Class<*> =
        cacheMap[key]?.let {
            DexClass(it).getInstance(ClassUtils.hostClassLoader)
        } ?: throw ClassNotFoundException(key).also { logMiss(key) }

    fun getMethod(key: String): Method =
        cacheMap[key]?.let {
            DexMethod(it).getMethodInstance(ClassUtils.hostClassLoader)
        } ?: throw NoSuchMethodException(key).also { logMiss(key) }

    /** 每个缺失的键只报一次，附带缓存文件状态，便于直接定位是读错文件还是键没生成。 */
    private fun logMiss(key: String) {
        if (!missedKeys.add(key)) return
        val file = runCatching { cacheFile }.getOrNull()
        LogUtils.w(TAG, "缓存缺少键 $key；文件=${file?.absolutePath}，存在=${file?.exists()}，" +
            "大小=${file?.length()}，键数=${cacheMap.size}，versionCode=${HostInfo.versionCode}")
    }
}
