package me.yxp.qfun.hook.qrcode

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import androidx.compose.runtime.Composable
import com.tencent.biz.qrcode.activity.QRLoginAuthActivity
import com.tencent.mobileqq.activity.SplashActivity
import com.tencent.open.agent.QuickLoginAuthorityActivity
import kotlinx.serialization.Serializable
import me.yxp.qfun.annotation.HookCategory
import me.yxp.qfun.annotation.HookItemAnnotation
import me.yxp.qfun.common.ModuleScope
import me.yxp.qfun.conf.ScanAccountConfig
import me.yxp.qfun.hook.base.BaseClickableHookItem
import me.yxp.qfun.ui.pages.configs.ScanAccountPage
import me.yxp.qfun.utils.hook.hookAfter
import me.yxp.qfun.utils.io.ObjectStore
import me.yxp.qfun.utils.log.LogUtils
import me.yxp.qfun.utils.qq.HostInfo
import me.yxp.qfun.utils.qq.QQCurrentEnv
import me.yxp.qfun.utils.qq.Toasts
import me.yxp.qfun.utils.reflect.findMethodOrNull
import me.yxp.qfun.utils.reflect.toClass
import mqq.app.MobileQQ
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 跨进程的扫码任务。切号会重启宿主，所以只能落盘传递。
 *
 * 注意 [STAGE_PREFER]：在扫一扫页面选了账号之后**并不会立刻切号**，
 * 只把"想用哪个账号"记下来，等扫到码、看清码的类型再决定怎么处理 ——
 * 游戏码可以直接在本地换授权账号，完全不用重启。
 */
@Serializable
data class ScanSwitchTask(
    val originUin: String = "",
    val targetUin: String = "",
    val stage: Int = STAGE_WAIT_SCAN,
    val timestamp: Long = 0L,
    val targetNick: String = ""
) {
    companion object {
        const val STAGE_WAIT_SCAN = 0
        const val STAGE_WAIT_CONFIRM = 1
        const val STAGE_RETURNING = 2

        /**
         * 待办已经把扫一扫拉起来了。
         *
         * 必须与 [STAGE_WAIT_SCAN] 区分开：否则用户在切号后没扫码就退出，
         * 任务会一直停在"等待扫码"，之后每次手动点扫一扫都被判成"自己拉起的"
         * 而静默跳过。
         */
        const val STAGE_SCAN_LAUNCHED = 3

        /**
         * 扫一扫页面已经选好了账号，但还没切号。
         *
         * 等到授权页再按码的类型处理：游戏码本地换授权账号（零重启），
         * QQ 登录码才需要真的切号重扫。
         */
        const val STAGE_PREFER = 4
    }
}

/**
 * 用另一个已登录的账号扫电脑上的登录码。
 *
 * ## 两种码，两条路（QQ 9.1.25 反编译确认）
 *
 * **游戏码 / 第三方 App 码** → [GAME_AUTH]（`QuickLoginAuthorityActivity`）
 * 这个页面本身就是 OpenSDK 的多账号授权页：账号列表来自
 * `com.tencent.open.d.b.j()`（= `MsfSdkUtils.getLoginedAccountList()` 的全部已登录账号），
 * 授权请求按 `uin` 走 `OpenTicketHelper.d(uin, callback)` 取票，与当前主账号无关。
 * 所以只要把页面的授权账号换成目标账号即可 —— 主进程不用切号、不用重启、不用重扫。
 *
 * 换账号用的是宿主自己的"账号选择结果"回调：
 * `doOnActivityResult(requestCode=100, resultCode=-1, Intent{"uin"})`，
 * 它内部就是 `login_success_uin / mAccountString` 那条赋值路径，
 * 比直接反射写混淆字段 `e` 稳。
 *
 * **QQ 登录码** → [QQ_AUTH]（`QRLoginAuthActivity`）
 * 这个码确认的是当前登录态本身，只能真切账号，所以保留原来的
 * "切号 → 重启 → 自动拉起扫一扫 → 确认后切回"流程。
 *
 * ## 为什么选账号不立刻切
 * 扫一扫页面还不知道用户要扫哪种码。先切号的话，扫游戏码等于白白重启两次。
 * 所以先落盘 [ScanSwitchTask.STAGE_PREFER]，到授权页再分叉。
 */
@HookItemAnnotation(
    "扫码选账号",
    "扫到码后用另一个已登录账号登录；游戏码直接换授权账号，无需重启",
    HookCategory.OTHER
)
object ScanWithOtherAccount : BaseClickableHookItem<ScanAccountConfig>(ScanAccountConfig.serializer()) {

    private const val SCANNER = "com.tencent.mobileqq.qrscan.activity.ScannerActivity"
    private const val DIRECT_LOGIN_API = "com.tencent.mobileqq.login.api.IDirectLoginService"
    private const val DIRECT_LOGIN_CALLBACK = "com.tencent.mobileqq.login.api.a"
    private const val QROUTE = "com.tencent.mobileqq.qroute.QRoute"

    /** 待办超过 10 分钟视为用户已经放弃 */
    private const val TASK_TIMEOUT_MS = 10 * 60 * 1000L

    /** 游戏码授权页换账号用的请求码，与宿主内部"选完账号回来"的值一致 */
    private const val GAME_AUTH_PICK_REQUEST_CODE = 100

    /** `QQCurrentEnv.currentUin` 在拿不到运行时时的回退值，等于"未知" */
    private const val SELF_UNKNOWN = "global"

    override val defaultConfig = ScanAccountConfig()

    override val isNeedRestart: Boolean = true

    /** 本次扫一扫是由待办流程自己拉起的，不再重复询问 */
    private val scannerLaunched = AtomicBoolean(false)

    /** "没有其它账号"只提示一次，避免每次扫码都打扰 */
    private val noAccountNotified = AtomicBoolean(false)

    private val taskFile: File
        get() = File(HostInfo.hostContext.filesDir, "_qfun_scan_switch.json")

    override fun onInit(): Boolean {
        if (!HostInfo.isQQ) return false
        return runCatching { SCANNER.toClass }.isSuccess
    }

    override fun onHook() {
        hookScannerLaunch()
        hookGameAuthCreate()
        hookQqAuthCreate()
        hookConfirmClick()
        hookAuthDestroy()
        hookSplashResume()
    }

    // ---------------------------------------------------------------- 扫一扫入口

    /**
     * 扫一扫页面起来后询问是否换号。
     *
     * 这里只记下选择，不立刻切号 —— 见类注释。
     * 自己拉起的这次扫一扫直接跳过询问（用户刚选过账号）。
     */
    private fun hookScannerLaunch() {
        try {
            val method = SCANNER.toClass.findMethodOrNull {
                name = "doOnCreate"
                paramCount = 1
            }
            if (method == null) {
                LogUtils.e(this, IllegalStateException("ScannerActivity.doOnCreate 未找到"))
                return
            }

            method.hookAfter(this) { param ->
                val activity = param.thisObject as? Activity ?: return@hookAfter

                // 本次是不是待办流程拉起的？除了进程内标记，还要看落盘的阶段 ——
                // 光信标记的话，万一拉起失败留了残值，之后每次手动扫码都会被静默跳过
                val launchedBySelf = scannerLaunched.compareAndSet(true, false)
                if (launchedBySelf) {
                    val task = readTask()
                    if (task != null &&
                        task.stage == ScanSwitchTask.STAGE_SCAN_LAUNCHED &&
                        task.targetUin == currentUin()
                    ) {
                        LogUtils.d("扫码选账号: 自己拉起的扫一扫，跳过询问")
                        return@hookAfter
                    }
                }

                discardStaleTask()
                if (!config.askInScanner) return@hookAfter

                ModuleScope.launchMainDelayed(350L) {
                    if (!activity.isFinishing) askUseOtherAccount(activity)
                }
            }
        } catch (t: Throwable) {
            LogUtils.e(this, t)
        }
    }

    private fun askUseOtherAccount(activity: Activity) {
        val accounts = otherAccounts()
        if (accounts.isEmpty()) {
            // 只提醒一次，避免每次扫码都弹
            if (noAccountNotified.compareAndSet(false, true)) {
                Toasts.toast("扫码选账号：没有检测到其它已登录账号")
            }
            return
        }

        runCatching {
            AlertDialog.Builder(activity)
                .setTitle("用其他账号扫这个码？")
                .setMessage(
                    "扫到游戏码后直接用别的账号登录（不用切号、不用重启，QQ 主账号不变）。" +
                            "扫到 QQ 登录码则需要切号后重扫一次。"
                )
                .setPositiveButton("选择账号") { _, _ -> pickAccount(activity, accounts) }
                // 明确选择"用当前账号"= 放弃换号，顺手清掉可能残留的旧待办
                .setNegativeButton("用当前账号") { _, _ -> clearTask() }
                .setCancelable(true)
                .show()
            LogUtils.d("扫码选账号: 已弹出换号询问，可选账号 ${accounts.size} 个")
        }.onFailure { LogUtils.e(this, it) }
    }

    private fun pickAccount(activity: Activity, accounts: List<AccountInfo>) {
        val labels = accounts.map { "${it.nick}（${uinSuffix(it.uin)}）" }.toTypedArray()
        runCatching {
            AlertDialog.Builder(activity)
                .setTitle("选择扫码账号")
                .setItems(labels) { _, which ->
                    accounts.getOrNull(which)?.let { startPrefer(it) }
                }
                .setNegativeButton("取消", null)
                .show()
        }.onFailure { LogUtils.e(this, it) }
    }

    /** 只记录偏好，不切号；真正怎么用等到授权页再决定 */
    private fun startPrefer(target: AccountInfo) {
        val origin = currentUin()
        if (origin.isBlank()) {
            Toasts.toast("扫码选账号：读取当前账号失败")
            return
        }
        if (origin == target.uin) {
            clearTask()
            return
        }

        writeTask(
            ScanSwitchTask(
                originUin = origin,
                targetUin = target.uin,
                stage = ScanSwitchTask.STAGE_PREFER,
                timestamp = System.currentTimeMillis(),
                targetNick = target.nick
            )
        )
        Toasts.toast("已选「${target.nick}」，扫到码后自动生效")
        LogUtils.d("扫码选账号: 记录偏好 origin=$origin target=${target.uin}")
    }

    // ---------------------------------------------------------------- 游戏码：本地换授权账号

    private fun hookGameAuthCreate() {
        runCatching {
            QuickLoginAuthorityActivity::class.java.findMethodOrNull {
                name = "doOnCreate"
                paramCount = 1
            }?.hookAfter(this) { param ->
                val activity = param.thisObject as? Activity ?: return@hookAfter
                // 页面要等 login() 走完（票据校验是异步的）才有可换的 e 字段
                ModuleScope.launchMainDelayed(800L) {
                    if (!activity.isFinishing) applyPendingForGame(activity)
                }
            }
        }.onFailure { LogUtils.e(this, it) }
    }

    /**
     * 扫到的是游戏码：直接把授权账号换成先前选的那个。
     *
     * 没选过就什么都不做 —— 不主动打扰，用户想换账号在扫一扫页面选即可。
     */
    private fun applyPendingForGame(activity: Activity) {
        val task = readTask() ?: return
        if (task.stage != ScanSwitchTask.STAGE_PREFER) return
        if (System.currentTimeMillis() - task.timestamp > TASK_TIMEOUT_MS) {
            clearTask()
            return
        }

        val self = currentUin()
        // 已经是目标账号（用户自己切过去了），不用再换
        if (self == task.targetUin) {
            clearTask()
            return
        }
        // 当前账号既不是发起时的账号、也不是目标账号 —— 这不是给本次扫码准备的任务。
        // 注意 :openSdk 进程可能读不到 AppRuntime，currentUin() 会回退成 "global"，
        // 这种情况按"未知"处理，照常切换（任务里的 target 是明确的）。
        if (self.isNotBlank() && self != SELF_UNKNOWN && self != task.originUin) {
            clearTask()
            return
        }

        if (switchGameAuthAccount(activity, task.targetUin)) {
            val nick = task.targetNick.ifBlank { uinSuffix(task.targetUin) }
            Toasts.toast("将以「$nick」登录，点确认登录即可")
            LogUtils.d("扫码选账号: 游戏码已本地切到 ${task.targetUin}")
        }
        // 游戏码不需要切回主账号，任务到此结束
        clearTask()
    }

    /**
     * 走宿主自己的"选完账号回来"回调：`doOnActivityResult(100, -1, Intent{"uin"})`。
     *
     * 它内部 = `mAccountString = uin` → `Q2()` → `login()`，
     * 也就是把授权账号换成目标 uin 并重新校验票据，不会动主进程的登录态。
     */
    private fun switchGameAuthAccount(activity: Activity, uin: String): Boolean = runCatching {
        val method = QuickLoginAuthorityActivity::class.java.findMethodOrNull {
            name = "doOnActivityResult"
            paramCount = 3
        } ?: error("QuickLoginAuthorityActivity.doOnActivityResult 未找到")

        method.invoke(
            activity,
            GAME_AUTH_PICK_REQUEST_CODE,
            -1,
            Intent().putExtra("uin", uin)
        )
        true
    }.getOrElse {
        LogUtils.e("ScanWithOtherAccount", it)
        false
    }

    // ---------------------------------------------------------------- QQ 登录码：切号重扫

    /** 进入确认页后：推进阶段，或对 QQ 登录码给出"需要切号"的选择 */
    private fun hookQqAuthCreate() {
        runCatching {
            QRLoginAuthActivity::class.java.findMethodOrNull {
                name = "doOnCreate"
                paramCount = 1
            }?.hookAfter(this) { param ->
                val activity = param.thisObject as? Activity ?: return@hookAfter
                ModuleScope.launchMainDelayed(250L) {
                    if (!activity.isFinishing) onQqAuthReady(activity)
                }
            }
        }.onFailure { LogUtils.e(this, it) }
    }

    private fun onQqAuthReady(activity: Activity) {
        val task = readTask() ?: return
        when (task.stage) {
            ScanSwitchTask.STAGE_PREFER -> {
                val self = currentUin()
                if (task.targetUin == self) {
                    clearTask()
                    return
                }
                if (System.currentTimeMillis() - task.timestamp > TASK_TIMEOUT_MS) {
                    clearTask()
                    return
                }
                askSwitchForQqCode(activity, task)
            }

            ScanSwitchTask.STAGE_WAIT_SCAN,
            ScanSwitchTask.STAGE_SCAN_LAUNCHED -> {
                if (task.targetUin != currentUin()) return
                writeTask(
                    task.copy(
                        stage = ScanSwitchTask.STAGE_WAIT_CONFIRM,
                        timestamp = System.currentTimeMillis()
                    )
                )
            }

            else -> Unit
        }
    }

    /**
     * QQ 登录码确认的是"当前登录账号"本身，没法像游戏码那样换授权账号，
     * 只能真切过去再扫一次。这里把选择权交给用户。
     */
    private fun askSwitchForQqCode(activity: Activity, task: ScanSwitchTask) {
        val nick = task.targetNick.ifBlank { uinSuffix(task.targetUin) }
        runCatching {
            AlertDialog.Builder(activity)
                .setTitle("要用「$nick」登录？")
                .setMessage(
                    "QQ 登录码确认的是当前登录的账号本身，只能先把 QQ 切到「$nick」再扫一次。" +
                            "切换后 QQ 会重启，然后自动打开扫一扫。"
                )
                .setPositiveButton("切换并重扫") { _, _ ->
                    startRealSwitch(activity, task)
                }
                .setNegativeButton("用当前账号") { _, _ -> clearTask() }
                .setCancelable(false)
                .show()
        }.onFailure { LogUtils.e(this, it) }
    }

    private fun startRealSwitch(activity: Activity, task: ScanSwitchTask) {
        writeTask(
            task.copy(
                stage = ScanSwitchTask.STAGE_WAIT_SCAN,
                timestamp = System.currentTimeMillis()
            )
        )
        scannerLaunched.set(false)
        runCatching { activity.finish() }
        ModuleScope.launchMainDelayed(400L) { performSwitch(task.targetUin) }
    }

    /**
     * 确认登录按钮。`L2(Z)` 的布尔参数就是"确认/取消"，取消走 `L2(false)`，
     * 所以只认 true。
     */
    private fun hookConfirmClick() {
        try {
            val method = QRLoginAuthActivity::class.java.findMethodOrNull {
                name = "L2"
                paramCount = 1
                returnType = void
            }
            if (method == null) {
                LogUtils.e(this, IllegalStateException("QRLoginAuthActivity.L2 未找到"))
                return
            }

            method.hookAfter(this) { param ->
                if (param.args.getOrNull(0) != true) return@hookAfter
                onConfirmed()
            }
        } catch (t: Throwable) {
            LogUtils.e(this, t)
        }
    }

    private fun onConfirmed() {
        val task = readTask() ?: return
        if (task.stage != ScanSwitchTask.STAGE_WAIT_CONFIRM) return

        // 当前就是原账号（用户中途又切回来了），或者用户关掉了自动切回
        if (task.originUin == currentUin() || !config.autoReturn) {
            clearTask()
            return
        }

        writeTask(task.copy(stage = ScanSwitchTask.STAGE_RETURNING, timestamp = System.currentTimeMillis()))

        val delay = config.returnDelayMs
            .coerceIn(ScanAccountConfig.DELAY_MIN, ScanAccountConfig.DELAY_MAX)
            .toLong()

        ModuleScope.launchMainDelayed(delay) { performSwitch(task.originUin) }
    }

    /** 用户进了确认页又退出（没点确认），把待办清掉，避免下次误触发切回 */
    private fun hookAuthDestroy() {
        runCatching {
            QRLoginAuthActivity::class.java.findMethodOrNull {
                name = "doOnDestroy"
                paramCount = 0
            }?.hookAfter(this) { _ ->
                val task = readTask() ?: return@hookAfter
                if (task.stage != ScanSwitchTask.STAGE_WAIT_CONFIRM) return@hookAfter

                // 留出缓冲：确认点击后那段延迟切号可能还没执行
                ModuleScope.launchMainDelayed(1500L) {
                    val current = readTask() ?: return@launchMainDelayed
                    if (current.stage == ScanSwitchTask.STAGE_WAIT_CONFIRM) clearTask()
                }
            }
        }.onFailure { LogUtils.e(this, it) }
    }

    // ---------------------------------------------------------------- 切号后拉起扫一扫

    private fun hookSplashResume() {
        runCatching {
            SplashActivity::class.java.findMethodOrNull {
                name = "onResume"
                paramCount = 0
            }?.hookAfter(this) { param ->
                val activity = param.thisObject as? Activity ?: return@hookAfter

                val task = readTask() ?: return@hookAfter
                // 已经切回原账号，任务完成，收工
                if (task.stage == ScanSwitchTask.STAGE_RETURNING && task.originUin == currentUin()) {
                    clearTask()
                    return@hookAfter
                }
                if (!config.autoLaunchScanner) return@hookAfter
                if (task.stage != ScanSwitchTask.STAGE_WAIT_SCAN) return@hookAfter
                if (task.targetUin != currentUin()) return@hookAfter
                if (!scannerLaunched.compareAndSet(false, true)) return@hookAfter

                // 新账号首启可能有欢迎页/引导弹窗，稍等一下再拉起
                ModuleScope.launchMainDelayed(1500L) {
                    // 任何提前退出都要把占位标志还回去，否则下次手动点扫一扫
                    // 会被当成"自己拉起的"而静默跳过询问
                    val current = readTask()
                    if (current == null ||
                        current.stage != ScanSwitchTask.STAGE_WAIT_SCAN ||
                        current.targetUin != currentUin()
                    ) {
                        scannerLaunched.set(false)
                        return@launchMainDelayed
                    }
                    writeTask(
                        current.copy(
                            stage = ScanSwitchTask.STAGE_SCAN_LAUNCHED,
                            timestamp = System.currentTimeMillis()
                        )
                    )
                    if (!launchScanner(activity)) scannerLaunched.set(false)
                }
            }
        }.onFailure { LogUtils.e(this, it) }
    }

    private fun launchScanner(activity: Activity): Boolean = runCatching {
        activity.startActivity(
            Intent().apply {
                setClassName(HostInfo.packageName, SCANNER)
                putExtra("from", "find_QR")
            }
        )
        true
    }.getOrElse {
        LogUtils.e(this, it)
        false
    }

    // ---------------------------------------------------------------- 宿主接口

    /**
     * `IDirectLoginService.switchAccount(uin, callback)`，宿主账号面板点账号走的也是它。
     * 直接调用比模拟点击稳定得多，也不受界面改版影响。
     */
    private fun performSwitch(uin: String) {
        if (uin.isBlank()) return

        runCatching {
            val apiClass = DIRECT_LOGIN_API.toClass
            val callbackClass = DIRECT_LOGIN_CALLBACK.toClass
            val api = QROUTE.toClass
                .getMethod("api", Class::class.java)
                .invoke(null, apiClass)

            // 回调只有 a()/b() 两个空方法，给个空实现即可
            val handler = java.lang.reflect.InvocationHandler { _, _, _ -> null }
            val callback = Proxy.newProxyInstance(
                callbackClass.classLoader,
                arrayOf<Class<*>>(callbackClass),
                handler
            )

            apiClass.getMethod("switchAccount", String::class.java, callbackClass)
                .invoke(api, uin, callback)
        }.onFailure { LogUtils.e(this, it) }
    }

    private data class AccountInfo(val uin: String, val nick: String)

    private fun otherAccounts(): List<AccountInfo> {
        val self = currentUin()
        val all = runCatching { MobileQQ.getMobileQQ().allAccounts.orEmpty() }
            .onFailure { LogUtils.e(this, it) }
            .getOrDefault(emptyList())

        val others = all.asSequence()
            .mapNotNull { account ->
                runCatching {
                    val uin = account.uin
                    if (uin.isBlank()) return@runCatching null
                    AccountInfo(uin, account.getAttribute("name", "").orEmpty().ifBlank { uin })
                }.getOrNull()
            }
            .filter { it.uin != self }
            .distinctBy { it.uin }
            .toList()

        LogUtils.d("扫码选账号: 当前=$self 账号总数=${all.size} 其它账号=${others.size}")
        return others
    }

    private fun currentUin(): String = runCatching { QQCurrentEnv.currentUin }.getOrDefault("")

    private fun uinSuffix(uin: String): String = if (uin.length > 4) "…${uin.takeLast(4)}" else uin

    // ---------------------------------------------------------------- 待办读写

    private fun readTask(): ScanSwitchTask? {
        if (!taskFile.exists()) return null
        return runCatching { ObjectStore.loadInline<ScanSwitchTask>(taskFile) }.getOrNull()
    }

    private fun writeTask(task: ScanSwitchTask) {
        runCatching { ObjectStore.saveInline(taskFile, task) }.onFailure { LogUtils.e(this, it) }
    }

    private fun clearTask() {
        runCatching { taskFile.delete() }
    }

    /** 清掉过期或与当前账号完全无关的残留任务 */
    private fun discardStaleTask() {
        val task = readTask() ?: return
        val expired = System.currentTimeMillis() - task.timestamp > TASK_TIMEOUT_MS
        val foreign = task.targetUin != currentUin() && task.originUin != currentUin()
        // 已经处在原账号，说明这次任务要么完成要么被放弃
        // PREFER 是"还没开始"的状态，不能按这个规则清
        val backHome = task.stage != ScanSwitchTask.STAGE_WAIT_SCAN &&
                task.stage != ScanSwitchTask.STAGE_PREFER &&
                task.originUin == currentUin()
        if (expired || foreign || backHome) clearTask()
    }

    @Composable
    override fun ConfigContent(onDismiss: () -> Unit) {
        ScanAccountPage(config, ::updateConfig, onDismiss)
    }
}
