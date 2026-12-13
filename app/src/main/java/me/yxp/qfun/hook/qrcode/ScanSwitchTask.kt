package me.yxp.qfun.hook.qrcode

import kotlinx.serialization.Serializable
import me.yxp.qfun.conf.ScanAccountConfig

/** Saved before switching so both QQ hot switches and process restarts can resume the request. */
@Serializable
data class ScanLaunchRequest(
    val intentParcel: String = "",
    val optionsParcel: String = "",
    val requestCode: Int = -1,
    val resultWho: String? = null
)

@Serializable
data class ScanSwitchTask(
    val originUin: String = "",
    val targetUin: String = "",
    val stage: Int = STAGE_WAIT_SCAN,
    val timestamp: Long = 0L,
    val targetNick: String = "",
    val options: ScanAccountConfig = ScanAccountConfig(),
    /** Retained only for reading old task files; QR contents never determine a local rejection. */
    val lastQrCode: String = "",
    val id: String = "",
    val launch: ScanLaunchRequest? = null,
    val switchProcessId: Int = 0,
    val switchConfirmed: Boolean = false
) {
    fun isExpired(now: Long): Boolean = timestamp <= 0L || now < timestamp || now - timestamp > TIMEOUT_MS

    fun continuesFor(currentUin: String): Boolean =
        originUin.isValidScanUin() && stage in ACTIVE_STAGES &&
            (currentUin == originUin || (targetUin.isValidScanUin() && currentUin == targetUin))

    fun sameFlow(other: ScanSwitchTask): Boolean =
        id.isNotBlank() && id == other.id && originUin == other.originUin && targetUin == other.targetUin

    /** A phone-side success must belong to the selected account and this waiting task. */
    fun canReturnAfterSuccess(currentUin: String): Boolean =
        stage == STAGE_WAIT_CONFIRM && hasDifferentAccounts() && targetUin == currentUin

    fun canOfferReturn(currentUin: String): Boolean =
        stage == STAGE_PHONE_CONFIRMED && hasDifferentAccounts() && targetUin == currentUin

    /**
     * The confirmation page closed without its success callback. Within a short window a manual
     * rescan must continue the same switched account instead of asking for the account again.
     */
    fun canResumeScan(currentUin: String, now: Long): Boolean =
        stage == STAGE_RESCAN && hasDifferentAccounts() && targetUin == currentUin &&
            now >= timestamp && now - timestamp <= RESCAN_WINDOW_MS

    /** Callback loss after a process restart is recovered from the actual logged-in runtime. */
    fun canLaunchWith(runtime: ScanRuntimeState, processId: Int): Boolean =
        stage == STAGE_WAIT_SCAN && launch != null && runtime.matches(targetUin) &&
            (switchConfirmed || (switchProcessId > 0 && switchProcessId != processId))

    fun sameConfirmation(other: ScanSwitchTask): Boolean =
        stage == STAGE_WAIT_CONFIRM && other.stage == STAGE_WAIT_CONFIRM &&
            originUin == other.originUin && targetUin == other.targetUin && timestamp == other.timestamp &&
            id == other.id

    internal fun hasDifferentAccounts(): Boolean = originUin.isValidScanUin() &&
        targetUin.isValidScanUin() && originUin != targetUin

    companion object {
        const val STAGE_WAIT_SCAN = 0
        const val STAGE_WAIT_CONFIRM = 1
        const val STAGE_RETURNING = 2
        const val STAGE_SCAN_LAUNCHED = 3
        const val STAGE_PREFER = 4
        const val STAGE_CURRENT = 5
        const val STAGE_CHOOSING = 6
        const val STAGE_PHONE_CONFIRMED = 7

        /** Confirmation page closed without a success callback; a rescan continues the same flow. */
        const val STAGE_RESCAN = 8
        private val ACTIVE_STAGES = STAGE_WAIT_SCAN..STAGE_RESCAN
        const val TIMEOUT_MS = 10 * 60 * 1000L
        const val RESCAN_WINDOW_MS = 60_000L
    }
}

/** Deliberately excludes the module's preference fallback for the current UIN. */
data class ScanRuntimeState(val accountUin: String = "", val currentUin: String = "", val loggedIn: Boolean = false) {
    fun matches(uin: String): Boolean =
        uin.isValidScanUin() && loggedIn && accountUin == uin && currentUin == uin
}

internal fun String.isValidScanUin(): Boolean = isNotEmpty() && all { it in '0'..'9' } && any { it != '0' }
