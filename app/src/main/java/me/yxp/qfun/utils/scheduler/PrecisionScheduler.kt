package me.yxp.qfun.utils.scheduler

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import com.tencent.mobileqq.msf.core.NetConnInfoCenter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import me.yxp.qfun.BuildConfig
import me.yxp.qfun.common.ModuleScope
import me.yxp.qfun.utils.qq.HostInfo
import java.util.Calendar
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

object PrecisionScheduler {

    private const val ACTION_ALARM = "${BuildConfig.APPLICATION_ID}.action.PRECISION_ALARM"
    private const val WAKELOCK_TAG = "QFun:Scheduler"

    /** 提前唤醒的容忍量：过高只会白白延长持锁时间，秒级余量足够覆盖系统延迟。 */
    private const val PRE_WAKE_SECONDS = 30

    /** 唤醒锁最长持有时间，任务异常时也不会长期占锁。 */
    private const val WAKELOCK_TIMEOUT_MS = (PRE_WAKE_SECONDS + 120) * 1000L

    private val context: Context get() = HostInfo.hostContext
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val taskQueue = PriorityBlockingQueue<ScheduledTask>()

    private val isProcessing = AtomicBoolean(false)

    private var processingJob: Job? = null

    
    private val diffTime: Long 
        get() = NetConnInfoCenter.servetTimeSecondInterv * 1000
        
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION_ALARM) {
                handleAlarmTrigger()
            }
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    fun init() {
        try {
            val filter = IntentFilter(ACTION_ALARM)
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
        } catch (_: Exception) {
        }
    }

    fun currentServerTime(): Long = NetConnInfoCenter.getServerTimeMillis()

    fun getNextMidnight(): Long {
        val c = Calendar.getInstance()
        c.timeInMillis = currentServerTime()
        c.set(Calendar.HOUR_OF_DAY, 0)
        c.set(Calendar.MINUTE, 0)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        c.add(Calendar.DAY_OF_YEAR, 1)
        return c.timeInMillis
    }


    fun addTask(task: ScheduledTask) {
        if (task.targetTime < currentServerTime()) {
            return
        }

        taskQueue.removeIf { it.id == task.id }
        taskQueue.add(task)

        val head = taskQueue.peek()
        if (head != null && head.id == task.id && isProcessing.get()) {
            processingJob?.cancel()
        }

        scheduleNextAlarm()
    }

    /** 功能被关闭时撤销待执行任务，避免关闭后仍然注册精确闹钟与唤醒锁。 */
    fun removeTask(id: String) {
        if (taskQueue.removeIf { it.id == id }) {
            scheduleNextAlarm()
        }
    }

    @SuppressLint("MissingPermission")
    private fun scheduleNextAlarm() {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(ACTION_ALARM)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val pi = PendingIntent.getBroadcast(context, 10086, intent, flags)

        val nextTask = taskQueue.peek()
        if (nextTask == null) {
            runCatching { am.cancel(pi) }
            return
        }

        val targetLocalTime = nextTask.targetTime - diffTime
        val triggerTime = targetLocalTime - (PRE_WAKE_SECONDS * 1000)

        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerTime, pi)
        } catch (_: Exception) {
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerTime, pi)
            } catch (_: Exception) {
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun handleAlarmTrigger() {
        if (!isProcessing.compareAndSet(false, true)) {
            return
        }

        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        // 只需要保持 CPU 可运行；FULL_WAKE_LOCK 会点亮并保持屏幕，纯属多余耗电。
        val wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKELOCK_TAG)

        processingJob = scope.launch {
            try {
                wakeLock.acquire(WAKELOCK_TIMEOUT_MS)
                while (isActive) {
                    val nextTask = taskQueue.peek()

                    if (nextTask == null ||
                        nextTask.targetTime - currentServerTime() > (PRE_WAKE_SECONDS + 5) * 1000L) {
                        break
                    }

                    if (!awaitTarget(nextTask)) continue

                    taskQueue.remove(nextTask)
                    ModuleScope.launchIO(nextTask.id) {
                        nextTask.action()
                    }
                }
            } finally {
                if (wakeLock.isHeld) wakeLock.release()
                isProcessing.set(false)
                scheduleNextAlarm()
            }
        }
    }

    /**
     * 单次挂起等待到目标时间，替代原先的 100ms 轮询与末段 `while` 空转：
     * 等待期间线程完全让出，不再占 CPU。任务被替换或移除时返回 false。
     * 服务端时间被校正等极端情况最多重算 32 次，保证不会永久挂起。
     */
    private suspend fun CoroutineScope.awaitTarget(task: ScheduledTask): Boolean {
        repeat(32) {
            if (!isActive) return false
            if (taskQueue.peek()?.id != task.id) return false
            val remaining = task.targetTime - currentServerTime()
            if (remaining <= 0) return true
            delay(remaining)
        }
        return taskQueue.peek()?.id == task.id
    }
}
