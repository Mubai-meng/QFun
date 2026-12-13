package me.yxp.qfun.hook.troop

import androidx.compose.runtime.Composable
import me.yxp.qfun.annotation.HookCategory
import me.yxp.qfun.annotation.HookItemAnnotation
import me.yxp.qfun.common.ModuleScope
import me.yxp.qfun.conf.TroopSetConfig
import me.yxp.qfun.hook.base.BaseClickableHookItem
import me.yxp.qfun.ui.pages.configs.TroopSelectorPage
import me.yxp.qfun.utils.qq.TroopTool
import me.yxp.qfun.utils.scheduler.PrecisionScheduler
import me.yxp.qfun.utils.scheduler.ScheduledTask

@HookItemAnnotation(
    "群打卡",
    "点击选择群聊",
    HookCategory.GROUP
)
object AutoGroupClockIn : BaseClickableHookItem<TroopSetConfig>(TroopSetConfig.serializer()) {

    override val defaultConfig: TroopSetConfig = TroopSetConfig()

    private const val TASK_ID_EXACT = "DailyClockIn_Exact"
    private const val TASK_ID_BACKUP = "DailyClockIn_Backup"
    private const val BACKUP_DELAY_MS = 60_000L
    private const val ONE_DAY_MS = 24 * 60 * 60 * 1000L

    /** 上次打卡的日期序号，进程内去重，避免准点与兜底任务重复打卡。 */
    private var lastClockInDay: Long = -1L

    private fun scheduleClockIn() {
        if (!isEnable) {
            PrecisionScheduler.removeTask(TASK_ID_EXACT)
            PrecisionScheduler.removeTask(TASK_ID_BACKUP)
            return
        }
        val targetMidnight = PrecisionScheduler.getNextMidnight()

        val preciseTask = ScheduledTask(
            TASK_ID_EXACT,
            targetMidnight
        ) {
            if (isEnable) clockInOnce()
        }

        // 兜底任务给准点任务留出 1 分钟余量：只有准点确实没跑成才会补一次，
        // 并且无论开关状态都继续续期，避免关闭一天后整条链断掉。
        val backupTask = ScheduledTask(
            TASK_ID_BACKUP,
            targetMidnight + BACKUP_DELAY_MS
        ) {
            if (isEnable) clockInOnce()
            scheduleClockIn()
        }

        PrecisionScheduler.addTask(preciseTask)
        PrecisionScheduler.addTask(backupTask)
    }

    /** 同一天只打卡一次：准点与兜底任务都到期时不会重复发送。 */
    private fun clockInOnce() {
        val day = PrecisionScheduler.currentServerTime() / ONE_DAY_MS
        if (day <= lastClockInDay) return
        lastClockInDay = day
        doClockIn()
    }

    private fun doClockIn() {
        config.selectedSet.forEach {
            ModuleScope.launchIO(name) {
                TroopTool.clockIn(it)
            }
        }
    }

    override fun onHook() {
        PrecisionScheduler.init()
        if (isEnable) scheduleClockIn()
    }

    override fun onEnableChanged(enabled: Boolean) {
        if (enabled) {
            scheduleClockIn()
        } else {
            PrecisionScheduler.removeTask(TASK_ID_EXACT)
            PrecisionScheduler.removeTask(TASK_ID_BACKUP)
        }
    }

    @Composable
    override fun ConfigContent(onDismiss: () -> Unit) {
        TroopSelectorPage(
            title = "选择你要打卡的群聊",
            currentConfig = config,
            onSave = ::updateConfig,
            onDismiss = onDismiss
        )
    }
}
