package me.yxp.qfun.hook.qrcode

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Bundle
import android.os.Parcel
import android.os.Process
import android.util.AtomicFile
import android.util.Base64
import android.util.Log
import androidx.compose.runtime.Composable
import com.tencent.biz.qrcode.activity.QRLoginAuthActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import me.yxp.qfun.annotation.HookCategory
import me.yxp.qfun.annotation.HookItemAnnotation
import me.yxp.qfun.common.ModuleScope
import me.yxp.qfun.conf.ScanAccountConfig
import me.yxp.qfun.hook.base.BaseClickableHookItem
import me.yxp.qfun.ui.pages.configs.ScanAccountPage
import me.yxp.qfun.utils.hook.hookAfter
import me.yxp.qfun.utils.hook.hookBefore
import me.yxp.qfun.utils.io.ObjectStore
import me.yxp.qfun.utils.log.LogUtils
import me.yxp.qfun.utils.qq.HostInfo
import me.yxp.qfun.utils.qq.QQCurrentEnv
import me.yxp.qfun.utils.qq.Toasts
import me.yxp.qfun.utils.reflect.callOriginal
import me.yxp.qfun.utils.reflect.findMethodOrNull
import me.yxp.qfun.utils.reflect.toClass
import mqq.app.AppRuntime
import mqq.app.MobileQQ
import java.io.File
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Pause the native launch before ScannerActivity can hand control to its camera process. */
@HookItemAnnotation(
    "扫码选账号",
    "点击扫一扫先选账号；切换完成后恢复原生扫码请求，手机确认后由用户决定切回",
    HookCategory.OTHER,
    process = "All"
)
object ScanWithOtherAccount : BaseClickableHookItem<ScanAccountConfig>(ScanAccountConfig.serializer()) {
    private const val TAG = "QFun-Scan"
    private const val SCANNER = "com.tencent.mobileqq.qrscan.activity.ScannerActivity"
    private const val QQ_AUTH = "com.tencent.biz.qrcode.activity.QRLoginAuthActivity"
    private const val OPEN_AUTH = "com.tencent.open.agent.QuickLoginAuthorityActivity"
    private const val DIRECT_LOGIN_API = "com.tencent.mobileqq.login.api.IDirectLoginService"
    private const val DIRECT_LOGIN_CALLBACK = "com.tencent.mobileqq.login.api.a"
    private const val QROUTE = "com.tencent.mobileqq.qroute.QRoute"
    private const val VERIFY_DATA = "KEY_QR_VERIFY_CODE_DATA"
    private const val VERIFY_ACCOUNT = "KEY_QR_VERIFY_ACCOUNT"

    override val defaultConfig = ScanAccountConfig()
    override val isNeedRestart: Boolean = true
    private val pages = WeakHashMap<Activity, PageState>()
    private val bypassLaunch = ThreadLocal.withInitial { false }
    private val taskLock = Any()
    private var pendingLaunch: PendingLaunch? = null
    private var coordinator: Job? = null
    private var coordinatingId: String? = null
    private var failedResumeId: String? = null

    private class PageState {
        var resumed = false
        var job: Job? = null
        var dialog: AlertDialog? = null
        var confirmation: ScanSwitchTask? = null
        var errorNotified = false
        var lastAuthorizationLog: String? = null
    }

    private class PendingLaunch(
        val id: String,
        val owner: WeakReference<Activity>,
        val receiver: Any,
        val method: Method,
        val args: Array<Any?>
    )

    private val taskFile: File
        get() = File(HostInfo.hostContext.filesDir, "_qfun_scan_switch.json")

    override fun onInit(): Boolean = HostInfo.isQQ

    override fun onHook() {
        if (HostInfo.processName != HostInfo.packageName &&
            HostInfo.processName != "${HostInfo.packageName}:openSdk") return
        // Old in-flight requests have no saved native launch and cannot safely be resumed.
        readTask()?.takeIf { it.id.isBlank() }?.let {
            clearTask()
            Log.i(TAG, "已结束旧版本扫码任务，请从扫一扫重新选择账号")
        }
        registerPageLifecycle()
        if (HostInfo.processName == HostInfo.packageName) hookScannerLaunch()
        hookAuthorization()
    }

    private fun hookScannerLaunch() {
        // Framework signatures are stable; hook them directly through the Zygisk engine.
        val starts = Instrumentation::class.java.declaredMethods.filter {
            it.name == "execStartActivity" && Intent::class.java in it.parameterTypes &&
                !it.returnType.isPrimitive
        }
        var installed = 0
        starts.forEach { method ->
            runCatching {
                method.isAccessible = true
                val intentIndex = method.parameterTypes.indexOf(Intent::class.java)
                method.hookBefore { param ->
                    if (bypassLaunch.get() == true) return@hookBefore
                    val intent = param.args[intentIndex] as? Intent ?: return@hookBefore
                    if (intent.component?.className != SCANNER) return@hookBefore
                    val task = readTask()
                    if (task != null && task.stage == ScanSwitchTask.STAGE_RESCAN) {
                        if (!isEnable) {
                            clearTask()
                            return@hookBefore
                        }
                        // The confirmation page closed without a success callback: keep the switched
                        // account and the origin briefly so a manual rescan continues this flow.
                        if (task.canResumeScan(currentUin(), System.currentTimeMillis())) {
                            Log.i(TAG, "上次授权页未完成确认，沿用已切换账号继续扫码")
                            return@hookBefore
                        }
                        clearTask()
                        Log.i(TAG, "上次扫码任务已超时或账号已变化，重新选择扫码账号")
                    }
                    if (task?.stage == ScanSwitchTask.STAGE_WAIT_SCAN &&
                        task.continuesFor(currentUin())) {
                        if (task.canLaunchWith(runtimeState(), Process.myPid())) {
                            markScannerLaunched(task)
                            Log.i(TAG, "目标账号手动打开扫一扫，沿用已选择账号")
                        } else {
                            param.result = null
                            Toasts.toast("账号仍在切换，请等待完成后再扫码")
                        }
                        return@hookBefore
                    }
                    if (!isEnable) return@hookBefore
                    // A second tap while the choice is open must not start a second camera.
                    if (pendingLaunch != null) {
                        param.result = null
                        return@hookBefore
                    }
                    val owner = param.args.filterIsInstance<Activity>().firstOrNull()
                        ?: activityFrom(param.args.filterIsInstance<Context>().firstOrNull())
                        ?: QQCurrentEnv.activity
                    if (owner == null || owner.isFinishing || owner.isDestroyed) {
                        Log.w(TAG, "扫码启动没有可用的所属窗口，保留原生调用")
                        return@hookBefore
                    }
                    val self = currentUin()
                    if (!self.isValidScanUin()) {
                        Log.w(TAG, "无法读取真实 runtime 账号，保留原生调用")
                        return@hookBefore
                    }
                    val request = runCatching {
                        val options = param.args.drop(intentIndex + 1).filterIsInstance<Bundle>().firstOrNull()
                        ScanLaunchRequest(
                            intentParcel = encodeParcel { intent.writeToParcel(it, 0) },
                            optionsParcel = options?.let { value -> encodeParcel { value.writeToParcel(it, 0) } }.orEmpty(),
                            requestCode = param.args.getOrNull(intentIndex + 1) as? Int ?: -1,
                            resultWho = param.args.getOrNull(intentIndex - 1) as? String
                        )
                    }.getOrElse {
                        Log.w(TAG, "原生扫码请求保存失败，保留原生调用", it)
                        return@hookBefore
                    }
                    val choosing = ScanSwitchTask(originUin = self, stage = ScanSwitchTask.STAGE_CHOOSING,
                        timestamp = System.currentTimeMillis(), options = config,
                        id = UUID.randomUUID().toString(), launch = request)
                    if (!writeTask(choosing)) return@hookBefore
                    val args = param.args.copyOf()
                    args[intentIndex] = Intent(intent)
                    val pending = PendingLaunch(choosing.id, WeakReference(owner), param.thisObject, method, args)
                    pendingLaunch = pending
                    param.result = null
                    Log.i(TAG, "已在扫码启动前暂停原生请求，requestCode=${request.requestCode}，" +
                        "options=${request.optionsParcel.isNotEmpty()}，caller=${owner.javaClass.name}")
                    ModuleScope.launchMain { chooseBeforeLaunch(owner, choosing, pending) }
                }
                installed++
            }.onFailure { Log.w(TAG, "扫码启动前拦截注册失败：${method.name}", it) }
        }
        check(installed > 0) { "没有可用的 Instrumentation.execStartActivity，扫码前选择未启用" }
        Log.i(TAG, "扫码启动前拦截已注册，重载数=$installed，进程=${HostInfo.processName}")
    }

    private suspend fun chooseBeforeLaunch(owner: Activity, task: ScanSwitchTask, pending: PendingLaunch) {
        val accounts = otherAccounts(task.originUin)
        if (accounts.isEmpty()) {
            clearTask()
            resumeNative(pending)
            return
        }
        val labels = arrayOf("使用当前账号") + accounts.map { "${it.nick}（${uinSuffix(it.uin)}）" }
        val shown = showDialog(owner) {
            AlertDialog.Builder(owner)
                .setTitle("选择扫码登录账号")
                .setItems(labels) { _, which ->
                    if (readTask()?.id != task.id) return@setItems
                    if (which == 0) {
                        val current = task.copy(targetUin = task.originUin, stage = ScanSwitchTask.STAGE_CURRENT,
                            launch = null, timestamp = System.currentTimeMillis())
                        writeTask(current)
                        resumeNative(pending)
                    } else {
                        val account = accounts.getOrNull(which - 1) ?: return@setItems
                        val switching = task.copy(targetUin = account.uin, targetNick = account.nick,
                            stage = ScanSwitchTask.STAGE_WAIT_SCAN, switchProcessId = Process.myPid(),
                            timestamp = System.currentTimeMillis())
                        if (!writeTask(switching)) {
                            Toasts.toast("扫码任务保存失败，请重试")
                            pendingLaunch = null
                            return@setItems
                        }
                        Log.i(TAG, "扫码前选择其它账号 ${uinSuffix(account.uin)}，开始原生切号")
                        startSwitch(switching)
                    }
                }
                .setNegativeButton("取消") { _, _ -> cancelChoice(task) }
                .setOnCancelListener { cancelChoice(task) }
        }
        if (!shown && readTask()?.id == task.id) {
            cancelChoice(task)
            Toasts.toast("账号选择窗口未能显示，请重新点击扫一扫")
        }
    }

    private fun cancelChoice(task: ScanSwitchTask) {
        if (readTask()?.id == task.id) clearTask()
        if (pendingLaunch?.id == task.id) pendingLaunch = null
        Log.i(TAG, "已取消本次扫码启动")
    }

    private fun startSwitch(task: ScanSwitchTask) {
        ensureCoordinator(task)
        performSwitch(task.targetUin) { success ->
            val current = readTask() ?: return@performSwitch
            if (!current.sameFlow(task) || current.stage != ScanSwitchTask.STAGE_WAIT_SCAN) return@performSwitch
            if (success) {
                writeTask(current.copy(switchConfirmed = true))
                Log.i(TAG, "原生切号成功回调，继续等待目标 runtime 与前台页面一致")
                ensureCoordinator(current)
            } else {
                clearTask()
                pendingLaunch = null
                Toasts.toast("账号切换失败，请在 QQ 中确认该账号仍可登录")
            }
        }
    }

    /** One coordinator is shared by hot-switch callbacks and Activity resumes after a restart. */
    private fun ensureCoordinator(task: ScanSwitchTask) {
        if (HostInfo.processName != HostInfo.packageName || task.id == failedResumeId) return
        if (task.stage !in setOf(ScanSwitchTask.STAGE_WAIT_SCAN, ScanSwitchTask.STAGE_RETURNING)) return
        if (coordinator?.isActive == true && coordinatingId == task.id) return
        coordinator?.cancel()
        coordinatingId = task.id
        coordinator = ModuleScope.launchMain {
            val deadline = System.currentTimeMillis() + 30_000L
            var stable = 0
            while (System.currentTimeMillis() < deadline) {
                val current = readTask() ?: return@launchMain
                if (!current.sameFlow(task)) return@launchMain
                val runtime = runtimeState()
                if (current.stage == ScanSwitchTask.STAGE_RETURNING) {
                    if (runtime.matches(current.originUin)) {
                        clearTask()
                        pendingLaunch = null
                        Toasts.toast("已切回原账号")
                        Log.i(TAG, "真实 runtime 已回到原账号，结束扫码任务")
                        return@launchMain
                    }
                } else if (current.stage == ScanSwitchTask.STAGE_WAIT_SCAN) {
                    val host = QQCurrentEnv.activity?.takeIf { isResumed(it) }
                    val pageRuntime = host?.let { activityRuntime(it) }
                    val ready = current.canLaunchWith(runtime, Process.myPid()) && host != null &&
                        (pageRuntime == null || pageRuntime.matches(current.targetUin))
                    stable = if (ready) stable + 1 else 0
                    if (stable >= 2 && host != null) {
                        if (!current.options.autoLaunchScanner) {
                            pendingLaunch = null
                            Toasts.toast("账号已切换，请点击扫一扫继续")
                            Log.i(TAG, "目标 runtime 已就绪，等待用户手动打开扫一扫")
                            return@launchMain
                        }
                        launchSavedScanner(current, host)
                        return@launchMain
                    }
                } else return@launchMain
                delay(250L)
            }
            failedResumeId = task.id
            pendingLaunch = null
            if (readTask()?.sameFlow(task) == true) clearTask()
            Log.w(TAG, "等待切号完成超时，已结束任务以允许重试，runtime=${runtimeDescription(runtimeState())}")
            Toasts.toast(if (task.stage == ScanSwitchTask.STAGE_RETURNING)
                "未等到切回完成，请使用 QQ 原生账号切换入口"
            else "未等到账号切换完成，请检查 QQ 登录状态后重新点击扫一扫")
        }
    }

    private fun launchSavedScanner(task: ScanSwitchTask, host: Activity) {
        val pending = pendingLaunch?.takeIf { it.id == task.id }
        val owner = pending?.owner?.get()
        if (pending != null && owner != null && isResumed(owner) &&
            activityRuntime(owner)?.matches(task.targetUin) != false) {
            if (!markScannerLaunched(task)) return
            if (!resumeNative(pending)) restoreLaunchFailure(task)
            return
        }
        val saved = task.launch ?: return
        // A destroyed caller cannot receive Activity/Fragment results in a new process.
        // Never silently turn such a request into an unrelated standalone launch.
        if (saved.requestCode >= 0 || saved.resultWho != null) {
            failedResumeId = task.id
            pendingLaunch = null
            Toasts.toast("账号已切换，原扫码页面已重建，请从原入口重新打开扫一扫")
            Log.w(TAG, "原扫码结果接收方已销毁，停止自动恢复，requestCode=${saved.requestCode}")
            return
        }
        runCatching {
            val intent = decodeParcel(saved.intentParcel) { Intent.CREATOR.createFromParcel(it) }
            intent.setExtrasClassLoader(HostInfo.hostContext.classLoader)
            require(intent.component?.className == SCANNER) { "保存的扫码组件不匹配" }
            val options = saved.optionsParcel.takeIf { it.isNotEmpty() }?.let { encoded ->
                decodeParcel(encoded) { Bundle.CREATOR.createFromParcel(it) }.apply {
                    classLoader = HostInfo.hostContext.classLoader
                }
            }
            check(markScannerLaunched(task)) { "扫码任务已改变" }
            withLaunchBypass { host.startActivityForResult(intent, saved.requestCode, options) }
            pendingLaunch = null
            Log.i(TAG, "进程/页面重建后已恢复原始扫码 Intent、来源和 options")
        }.onFailure {
            Log.w(TAG, "恢复原生扫码请求失败", it)
            restoreLaunchFailure(task)
        }
    }

    private fun restoreLaunchFailure(task: ScanSwitchTask) {
        if (readTask()?.sameFlow(task) == true) writeTask(task.copy(stage = ScanSwitchTask.STAGE_WAIT_SCAN))
        failedResumeId = task.id
        pendingLaunch = null
        Toasts.toast("账号已切换，自动打开失败，请手动点击扫一扫")
    }

    private fun markScannerLaunched(task: ScanSwitchTask): Boolean = writeTask(task.copy(
        stage = ScanSwitchTask.STAGE_SCAN_LAUNCHED, timestamp = System.currentTimeMillis()))

    private fun resumeNative(pending: PendingLaunch): Boolean {
        pendingLaunch = null
        val owner = pending.owner.get()
        if (owner == null || owner.isFinishing || owner.isDestroyed) return false
        return runCatching {
            withLaunchBypass { pending.method.callOriginal(pending.receiver, *pending.args) }
            Log.i(TAG, "已恢复原生扫码启动调用：${pending.method.name}")
            true
        }.getOrElse {
            Log.w(TAG, "恢复原生扫码启动调用失败", it)
            Toasts.toast("打开扫一扫失败，请重试")
            false
        }
    }

    private inline fun <T> withLaunchBypass(block: () -> T): T {
        val previous = bypassLaunch.get()
        bypassLaunch.set(true)
        return try { block() } finally { bypassLaunch.set(previous) }
    }

    private fun registerPageLifecycle() {
        val application = HostInfo.hostContext.applicationContext as? Application
            ?: error("无法取得宿主 Application")
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                pages.getOrPut(activity) { PageState() }
            }

            override fun onActivityResumed(activity: Activity) {
                val state = pages.getOrPut(activity) { PageState() }
                state.resumed = true
                if (activity.javaClass.name in setOf(QQ_AUTH, OPEN_AUTH)) bindAuthorization(activity)
                val task = readTask() ?: return
                ensureCoordinator(task)
                if (task.canOfferReturn(currentUin())) scheduleReturnOffer(activity)
            }

            override fun onActivityPrePaused(activity: Activity) = pausePage(activity)
            override fun onActivityPaused(activity: Activity) = pausePage(activity)
            override fun onActivityDestroyed(activity: Activity) {
                val expected = pages[activity]?.confirmation
                pausePage(activity)
                if (!activity.isChangingConfigurations && activity.javaClass.name == QQ_AUTH) {
                    downgradeClosedConfirmation(expected)
                }
                if (pendingLaunch?.owner?.get() === activity) {
                    val pending = pendingLaunch
                    pendingLaunch = null
                    readTask()?.takeIf { it.id == pending?.id && it.stage == ScanSwitchTask.STAGE_CHOOSING }
                        ?.let { clearTask() }
                }
                pages.remove(activity)
            }
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        })
    }

    /**
     * The confirmation page can close without its success callback (host auto close, error page or
     * back press). Keep the switched account and the origin so a manual rescan can still confirm
     * and offer the return, instead of dropping the whole flow and stranding the user.
     */
    private fun downgradeClosedConfirmation(expected: ScanSwitchTask?) {
        val task = readTask() ?: return
        if (!task.hasDifferentAccounts()) return
        val bound = expected != null && task.sameConfirmation(expected)
        if (!bound && task.stage != ScanSwitchTask.STAGE_WAIT_CONFIRM) return
        if (readTask()?.id != task.id) return
        if (writeTask(task.copy(stage = ScanSwitchTask.STAGE_RESCAN, launch = null,
                timestamp = System.currentTimeMillis()))) {
            Log.i(TAG, "授权页已关闭但没有手机确认成功回调，保留切号上下文，重扫可继续")
        }
    }

    private fun pausePage(activity: Activity) {
        val state = pages[activity] ?: return
        state.resumed = false
        state.job?.cancel()
        state.job = null
        val dialog = state.dialog
        state.dialog = null
        runCatching { dialog?.dismiss() }.onFailure { Log.w(TAG, "关闭扫码窗口失败", it) }
        val pending = pendingLaunch
        if (pending?.owner?.get() === activity && readTask()?.stage == ScanSwitchTask.STAGE_CHOOSING) {
            readTask()?.let { cancelChoice(it) }
        }
    }

    private fun isResumed(activity: Activity): Boolean = pages[activity]?.resumed == true &&
        !activity.isFinishing && !activity.isDestroyed

    private suspend fun showDialog(activity: Activity, build: () -> AlertDialog.Builder): Boolean {
        // Only the caller's window is used; the scanner has not been started yet.
        repeat(10) {
            if (!isResumed(activity)) return false
            val decor = activity.window?.decorView
            if (decor?.isAttachedToWindow == true && decor.windowToken != null) {
                val state = pages[activity] ?: return false
                val shown = runCatching {
                    state.dialog?.dismiss()
                    val dialog = build().create()
                    state.dialog = dialog
                    dialog.setOnDismissListener { if (state.dialog === dialog) state.dialog = null }
                    dialog.show()
                }
                if (shown.isSuccess) return true
                state.dialog = null
                Log.w(TAG, "扫码窗口显示失败", shown.exceptionOrNull())
            }
            delay(50L)
        }
        return false
    }

    private fun bindAuthorization(activity: Activity) {
        val task = readTask() ?: return
        if (task.stage !in setOf(ScanSwitchTask.STAGE_WAIT_SCAN, ScanSwitchTask.STAGE_SCAN_LAUNCHED,
                ScanSwitchTask.STAGE_WAIT_CONFIRM, ScanSwitchTask.STAGE_RESCAN) ||
            task.targetUin == task.originUin) return
        if (!logAuthorization(activity, task, "授权页就绪")) return
        val state = pages.getOrPut(activity) { PageState() }
        val waiting = if (task.stage == ScanSwitchTask.STAGE_WAIT_CONFIRM) task else task.copy(
            stage = ScanSwitchTask.STAGE_WAIT_CONFIRM, launch = null, timestamp = System.currentTimeMillis())
        if (writeTask(waiting)) state.confirmation = waiting
        // Never open an account picker here: scanning must already use the selected runtime.
    }

    private fun hookAuthorization() {
        val clazz = QRLoginAuthActivity::class.java
        runCatching {
            val confirm = clazz.findMethodOrNull { name = "L2"; paramTypes(boolean); returnType = void }
                ?: error("QRLoginAuthActivity.L2 未找到")
            confirm.hookBefore { param ->
                val activity = param.thisObject as? Activity ?: return@hookBefore
                val task = readTask() ?: return@hookBefore
                if (task.targetUin == task.originUin || !task.targetUin.isValidScanUin()) return@hookBefore
                if (!logAuthorization(activity, task, "提交确认前")) {
                    param.result = null
                    Toasts.toast("授权账号与选择账号不一致，请返回并重新打开扫一扫")
                    return@hookBefore
                }
                bindAuthorization(activity)
            }
        }.onFailure { Log.w(TAG, "授权提交前账号检查未启用", it) }
        runCatching {
            val success = clazz.findMethodOrNull { name = "j3"; paramCount = 0; returnType = void }
                ?: error("QRLoginAuthActivity.j3 未找到，不提供切回提示")
            success.hookAfter { param ->
                val activity = param.thisObject as? Activity ?: return@hookAfter
                onPhoneConfirmed(activity)
            }
        }.onFailure { LogUtils.e(this, it) }
        runCatching {
            clazz.findMethodOrNull { name = "i3"; paramCount = 1; returnType = void }?.hookAfter { param ->
                val activity = param.thisObject as? Activity ?: return@hookAfter
                val state = pages[activity] ?: return@hookAfter
                if (readTask() == null || state.errorNotified) return@hookAfter
                state.errorNotified = true
                Log.w(TAG, "宿主授权页报告错误，保留原生错误信息，不推断二维码重复失效")
            }
        }.onFailure { Log.w(TAG, "授权错误诊断未启用", it) }
    }

    private fun logAuthorization(activity: Activity, task: ScanSwitchTask, event: String): Boolean {
        val runtime = runtimeState()
        val pageRuntime = activityRuntime(activity)
        val verified = runCatching { activity.intent?.getBundleExtra(VERIFY_DATA)?.getString(VERIFY_ACCOUNT) }
            .getOrNull().orEmpty()
        val cached = activity.javaClass.declaredFields.filter {
            !Modifier.isStatic(it.modifiers) && AppRuntime::class.java.isAssignableFrom(it.type)
        }.mapNotNull { field ->
            runCatching { field.isAccessible = true; snapshot(field.get(activity) as? AppRuntime) }.getOrNull()
        }
        val matches = runtime.matches(task.targetUin) && pageRuntime?.matches(task.targetUin) == true &&
            (verified.isEmpty() || verified == task.targetUin) && cached.all { it.matches(task.targetUin) }
        // 授权页多次 resume 会重复走到这里，内容相同的日志只保留一条。
        val message = "$event：selected=${uinSuffix(task.targetUin)}，" +
            "global=${runtimeDescription(runtime)}，activity=${runtimeDescription(pageRuntime)}，" +
            "verify=${uinSuffix(verified)}，cached=${cached.joinToString { runtimeDescription(it) }}，一致=$matches"
        val state = pages[activity]
        if (state == null || state.lastAuthorizationLog != message) {
            state?.lastAuthorizationLog = message
            Log.i(TAG, message)
        }
        return matches
    }

    private fun onPhoneConfirmed(activity: Activity) {
        Log.i(TAG, "收到手机侧原生授权成功回调；电脑端最终登录状态尚未确认")
        val task = readTask()
        if (task == null) {
            Log.w(TAG, "手机确认回调到达时已无扫码任务，无法提供切回提示")
            return
        }
        val expected = pages[activity]?.confirmation
        if (expected != null && !task.sameConfirmation(expected)) {
            Log.w(TAG, "手机确认回调来自旧的授权页，忽略：selected=${uinSuffix(task.targetUin)}")
            return
        }
        val current = currentUin()
        if (!task.canReturnAfterSuccess(current) && !task.canOfferReturn(current)) {
            Log.w(TAG, "手机确认回调与当前扫码任务不匹配，未提供切回提示：" +
                "selected=${uinSuffix(task.targetUin)}，now=${uinSuffix(current)}，stage=${task.stage}")
            return
        }
        if (!logAuthorization(activity, task, "手机确认回调")) return
        pendingLaunch = null
        if (!task.options.autoReturn) {
            clearTask()
            Toasts.toast("手机端已确认，请检查电脑端登录结果；保持当前账号")
            return
        }
        val confirmed = task.copy(stage = ScanSwitchTask.STAGE_PHONE_CONFIRMED,
            launch = null, timestamp = System.currentTimeMillis())
        if (!writeTask(confirmed)) return
        Toasts.toast("手机端已确认，请先检查电脑端，确认登录后再切回")
        QQCurrentEnv.activity?.let { scheduleReturnOffer(it) }
    }

    private fun scheduleReturnOffer(activity: Activity) {
        if (HostInfo.processName != HostInfo.packageName || activity.javaClass.name in setOf(SCANNER, QQ_AUTH, OPEN_AUTH)) return
        val state = pages[activity] ?: return
        if (!isResumed(activity) || state.job?.isActive == true || state.dialog?.isShowing == true) return
        state.job = ModuleScope.launchMainDelayed(200L) {
            val task = readTask() ?: return@launchMainDelayed
            if (!task.canOfferReturn(currentUin())) return@launchMainDelayed
            showDialog(activity) {
                AlertDialog.Builder(activity)
                    .setTitle("请确认电脑端登录结果")
                    .setMessage("手机端已收到授权成功回调。请先查看电脑端是否已登录；" +
                        "尚未登录时请保持当前账号，不要提前切回。")
                    .setPositiveButton("电脑端已登录，切回") { _, _ -> returnToOrigin(task) }
                    .setNegativeButton("保持当前账号") { _, _ ->
                        if (readTask()?.sameFlow(task) == true) clearTask()
                    }
                    .setOnCancelListener {
                        if (readTask()?.sameFlow(task) == true) clearTask()
                    }
            }
        }
    }

    private fun returnToOrigin(expected: ScanSwitchTask) {
        val task = readTask() ?: return
        if (!task.sameFlow(expected) || !task.canOfferReturn(currentUin())) return
        val returning = task.copy(stage = ScanSwitchTask.STAGE_RETURNING, timestamp = System.currentTimeMillis())
        if (!writeTask(returning)) return
        failedResumeId = null
        Log.i(TAG, "用户已确认电脑端登录，开始原生切回")
        ensureCoordinator(returning)
        performSwitch(task.originUin) { success ->
            if (readTask()?.sameFlow(returning) != true) return@performSwitch
            if (!success) {
                writeTask(task)
                Toasts.toast("切回失败，请使用 QQ 原生账号切换入口")
            } else {
                Log.i(TAG, "原生切回回调成功，等待真实 runtime 回到原账号后再清理任务")
            }
        }
    }

    private fun performSwitch(uin: String, onComplete: (Boolean) -> Unit) {
        val delivered = AtomicBoolean(false)
        fun deliver(success: Boolean) {
            if (delivered.compareAndSet(false, true)) ModuleScope.launchMain { onComplete(success) }
        }
        runCatching {
            require(uin.isValidScanUin())
            val apiClass = DIRECT_LOGIN_API.toClass
            val callbackClass = DIRECT_LOGIN_CALLBACK.toClass
            require(callbackClass.methods.any { it.name == "a" && it.parameterCount == 0 } &&
                callbackClass.methods.any { it.name == "b" && it.parameterCount == 0 }) { "原生切号回调签名不匹配" }
            val api = QROUTE.toClass.getMethod("api", Class::class.java).invoke(null, apiClass)
            val callback = Proxy.newProxyInstance(callbackClass.classLoader, arrayOf(callbackClass)) { proxy, method, args ->
                when (method.name) {
                    "toString" -> "QFunScanAccountCallback"
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> args?.firstOrNull() === proxy
                    "a" -> { deliver(true); null }
                    "b" -> { deliver(false); null }
                    else -> null
                }
            }
            apiClass.getMethod("switchAccount", String::class.java, callbackClass).invoke(api, uin, callback)
        }.onFailure {
            Log.w(TAG, "原生账号切换调用失败", it)
            deliver(false)
        }
    }

    private data class AccountInfo(val uin: String, val nick: String)

    private fun otherAccounts(self: String): List<AccountInfo> = runCatching {
        MobileQQ.getMobileQQ().allAccounts.orEmpty().mapNotNull { account ->
            val uin = account.uin
            if (!uin.isValidScanUin() || uin == self) null else AccountInfo(uin,
                account.getAttribute("name", "").orEmpty().ifBlank { uinSuffix(uin) })
        }.distinctBy { it.uin }
    }.getOrElse { LogUtils.e(this, it); emptyList() }

    private fun runtimeState(): ScanRuntimeState =
        runCatching { snapshot(MobileQQ.getMobileQQ().peekAppRuntime()) }.getOrNull() ?: ScanRuntimeState()

    private fun snapshot(runtime: AppRuntime?): ScanRuntimeState? = runtime?.let {
        ScanRuntimeState(it.currentAccountUin.orEmpty(), it.currentUin.orEmpty(), it.isLogin)
    }

    private fun activityRuntime(activity: Activity): ScanRuntimeState? = runCatching {
        var type: Class<*>? = activity.javaClass
        while (type != null) {
            val method = type.declaredMethods.firstOrNull {
                it.name == "getAppRuntime" && it.parameterCount == 0 &&
                    AppRuntime::class.java.isAssignableFrom(it.returnType)
            }
            if (method != null) {
                method.isAccessible = true
                return@runCatching snapshot(method.invoke(activity) as? AppRuntime)
            }
            type = type.superclass
        }
        null
    }.getOrNull()

    private fun runtimeDescription(state: ScanRuntimeState?): String = state?.let {
        "${uinSuffix(it.accountUin)}/${uinSuffix(it.currentUin)}/login=${it.loggedIn}"
    } ?: "unavailable"

    private fun currentUin(): String = runtimeState().currentUin
    private fun uinSuffix(uin: String): String = if (uin.length > 4) "…${uin.takeLast(4)}" else uin.ifEmpty { "unknown" }

    private fun activityFrom(context: Context?): Activity? {
        var current = context
        repeat(10) {
            if (current is Activity) return current
            current = (current as? ContextWrapper)?.baseContext ?: return null
        }
        return null
    }

    private fun encodeParcel(write: (Parcel) -> Unit): String {
        val parcel = Parcel.obtain()
        return try {
            write(parcel)
            Base64.encodeToString(parcel.marshall(), Base64.NO_WRAP)
        } finally { parcel.recycle() }
    }

    private fun <T> decodeParcel(encoded: String, read: (Parcel) -> T): T {
        val parcel = Parcel.obtain()
        return try {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            parcel.unmarshall(bytes, 0, bytes.size)
            parcel.setDataPosition(0)
            read(parcel)
        } finally { parcel.recycle() }
    }

    private fun readTask(): ScanSwitchTask? = synchronized(taskLock) {
        val task = runCatching {
            AtomicFile(taskFile).openRead().bufferedReader(Charsets.UTF_8).use {
                ObjectStore.json.decodeFromString(ScanSwitchTask.serializer(), it.readText())
            }
        }.onFailure { if (taskFile.exists()) Log.w(TAG, "读取扫码任务失败", it) }.getOrNull() ?: return@synchronized null
        if (task.isExpired(System.currentTimeMillis())) {
            clearTask()
            null
        } else task
    }

    private fun writeTask(task: ScanSwitchTask): Boolean = synchronized(taskLock) {
        val file = AtomicFile(taskFile)
        val stream = runCatching { file.startWrite() }.getOrElse {
            Log.w(TAG, "创建扫码任务文件失败", it)
            return@synchronized false
        }
        runCatching {
            stream.write(ObjectStore.json.encodeToString(ScanSwitchTask.serializer(), task).toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
            true
        }.getOrElse {
            file.failWrite(stream)
            Log.w(TAG, "保存扫码任务失败", it)
            false
        }
    }

    private fun clearTask() = synchronized(taskLock) {
        runCatching { AtomicFile(taskFile).delete() }.onFailure { LogUtils.e(this, it) }
        Unit
    }

    @Composable
    override fun ConfigContent(onDismiss: () -> Unit) {
        ScanAccountPage(config, ::updateConfig, onDismiss)
    }
}
