package me.yxp.qfun.hook.base

import me.yxp.qfun.generated.HookRegistry
import java.lang.reflect.ParameterizedType

abstract class BaseApiHookItem<T : Listener> : BaseHookItem() {


    @Suppress("UNCHECKED_CAST")
    val listenerSet: MutableSet<T> by lazy {

        val superclass = this::class.java.genericSuperclass

        if (superclass !is ParameterizedType) {
            throw IllegalStateException("Class ${this::class.java.name} must inherit BaseApiHookItem with a generic type.")
        }

        val listenerClass = superclass.actualTypeArguments[0] as Class<T>


        HookRegistry.hookItems
            .filter { listenerClass.isInstance(it) }
            .map { it as T }
            .toMutableSet()

    }

    abstract fun loadHook()

    fun addListener(listener: T) {
        listenerSet.add(listener)
    }

    fun removeListener(listener: T) {
        listenerSet.remove(listener)
    }

    /** 没有任何启用中的监听者时，调用方可以跳过消息回查等昂贵流程。 */
    protected fun hasEnabledListener(): Boolean =
        listenerSet.any { it !is BaseSwitchHookItem || it.isEnable }

    protected inline fun forEachChecked(action: (T) -> Unit) {
        for (listener in listenerSet) {
            if (listener !is BaseSwitchHookItem || listener.isEnable)
                action(listener)
        }
    }

}

interface Listener

