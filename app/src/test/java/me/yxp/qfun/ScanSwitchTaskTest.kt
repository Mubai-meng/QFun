package me.yxp.qfun

import kotlinx.serialization.json.Json
import me.yxp.qfun.conf.ScanAccountConfig
import me.yxp.qfun.hook.qrcode.ScanLaunchRequest
import me.yxp.qfun.hook.qrcode.ScanRuntimeState
import me.yxp.qfun.hook.qrcode.ScanSwitchTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanSwitchTaskTest {
    private val task = ScanSwitchTask("10001", "10002", ScanSwitchTask.STAGE_WAIT_CONFIRM, 10_000L,
        id = "flow-1")
    private val runtime = ScanRuntimeState("10002", "10002", true)
    private val launchTask = task.copy(stage = ScanSwitchTask.STAGE_WAIT_SCAN,
        launch = ScanLaunchRequest("intent-parcel", "options-parcel", -1), switchProcessId = 10)

    @Test
    fun phoneSuccessRequiresTheSelectedAccountAndAWaitingConfirmation() {
        assertTrue(task.canReturnAfterSuccess("10002"))
        listOf("10001", "10003", "global", "").forEach { assertFalse(task.canReturnAfterSuccess(it)) }
    }

    @Test
    fun aButtonClickOrRescanStageCannotAuthorizeAReturn() {
        listOf(ScanSwitchTask.STAGE_CHOOSING, ScanSwitchTask.STAGE_PREFER,
            ScanSwitchTask.STAGE_WAIT_SCAN, ScanSwitchTask.STAGE_SCAN_LAUNCHED,
            ScanSwitchTask.STAGE_CURRENT, ScanSwitchTask.STAGE_RETURNING,
            ScanSwitchTask.STAGE_PHONE_CONFIRMED, ScanSwitchTask.STAGE_RESCAN).forEach {
            assertFalse(task.copy(stage = it).canReturnAfterSuccess("10002"))
        }
    }

    @Test
    fun unknownOriginOrSameAccountNeverOffersAReturn() {
        listOf("global", "", "10002").forEach { origin ->
            val invalid = task.copy(originUin = origin)
            assertFalse(invalid.canReturnAfterSuccess("10002"))
            assertFalse(invalid.copy(stage = ScanSwitchTask.STAGE_PHONE_CONFIRMED).canOfferReturn("10002"))
        }
    }

    @Test
    fun returnChoiceRequiresPhoneConfirmationAndTheSelectedAccount() {
        assertFalse(task.canOfferReturn("10002"))
        val confirmed = task.copy(stage = ScanSwitchTask.STAGE_PHONE_CONFIRMED)
        assertTrue(confirmed.canOfferReturn("10002"))
        assertFalse(confirmed.canOfferReturn("10001"))
        assertFalse(confirmed.copy(stage = ScanSwitchTask.STAGE_RETURNING).canOfferReturn("10002"))
    }

    @Test
    fun staleOrOtherPagesConfirmationCannotFinishANewTask() {
        assertTrue(task.sameConfirmation(task.copy()))
        assertFalse(task.sameConfirmation(task.copy(timestamp = 11_000L)))
        assertFalse(task.sameConfirmation(task.copy(targetUin = "10003")))
        assertFalse(task.sameConfirmation(task.copy(stage = ScanSwitchTask.STAGE_PREFER)))
        assertFalse(task.sameConfirmation(task.copy(id = "flow-2")))
    }

    @Test
    fun taskContinuesOnlyForItsOriginOrSelectedAccount() {
        assertTrue(task.continuesFor("10001"))
        assertTrue(task.continuesFor("10002"))
        assertFalse(task.continuesFor("10003"))
        assertFalse(task.continuesFor("global"))
        assertFalse(task.copy(originUin = "").continuesFor("10002"))
        assertTrue(task.copy(stage = ScanSwitchTask.STAGE_PHONE_CONFIRMED).continuesFor("10002"))
        assertTrue(task.copy(stage = ScanSwitchTask.STAGE_RESCAN).continuesFor("10002"))
        assertFalse(task.copy(stage = ScanSwitchTask.STAGE_RESCAN + 1).continuesFor("10002"))
    }

    @Test
    fun configurationAndNativeLaunchSurviveAccountSwitchSerialization() {
        val options = ScanAccountConfig(askInScanner = false, autoReturn = false,
            returnDelayMs = 2500, autoLaunchScanner = false)
        val beforeSwitch = launchTask.copy(options = options)
        val persisted = Json.encodeToString(ScanSwitchTask.serializer(), beforeSwitch)
        val resumed = Json.decodeFromString(ScanSwitchTask.serializer(), persisted)
        assertEquals(beforeSwitch, resumed)
        assertEquals(options, resumed.copy(stage = ScanSwitchTask.STAGE_RETURNING).options)
        assertEquals("options-parcel", resumed.launch?.optionsParcel)
        assertEquals(-1, resumed.launch?.requestCode)
    }

    @Test
    fun previousTaskFormatRemainsReadable() {
        val persisted = """{"originUin":"10001","targetUin":"10002","stage":1,"timestamp":10000}"""
        val resumed = Json.decodeFromString(ScanSwitchTask.serializer(), persisted)
        assertEquals(ScanAccountConfig(), resumed.options)
        assertEquals(null, resumed.launch)
        assertEquals("", resumed.id)
        assertTrue(resumed.canReturnAfterSuccess("10002"))
        assertFalse(resumed.sameFlow(resumed))
    }

    @Test
    fun abandonedAndFutureDatedTasksExpire() {
        assertFalse(task.isExpired(10_001L))
        assertTrue(task.isExpired(10_000L + ScanSwitchTask.TIMEOUT_MS + 1L))
        assertTrue(task.isExpired(9_999L))
        assertTrue(task.copy(timestamp = 0L).isExpired(10_001L))
    }

    @Test
    fun hotSwitchWaitsForNativeSuccessEvenIfGlobalUinChanged() {
        assertFalse(launchTask.canLaunchWith(runtime, 10))
        assertTrue(launchTask.copy(switchConfirmed = true).canLaunchWith(runtime, 10))
    }

    @Test
    fun restartCanRecoverWithoutThePreviousProcessesCallback() {
        assertTrue(launchTask.canLaunchWith(runtime, 11))
        assertFalse(launchTask.canLaunchWith(runtime.copy(loggedIn = false), 11))
        assertFalse(launchTask.copy(switchProcessId = 0).canLaunchWith(runtime, 11))
    }

    @Test
    fun matchingCurrentUinAloneDoesNotMeanRuntimeReady() {
        val confirmed = launchTask.copy(switchConfirmed = true)
        assertFalse(confirmed.canLaunchWith(runtime.copy(accountUin = "10001"), 10))
        assertFalse(confirmed.canLaunchWith(runtime.copy(currentUin = "10001"), 10))
        assertFalse(confirmed.canLaunchWith(runtime.copy(loggedIn = false), 10))
        assertFalse(confirmed.canLaunchWith(ScanRuntimeState(), 10))
        assertFalse(ScanRuntimeState("global", "global", true).matches("global"))
    }

    @Test
    fun aCompletedLaunchOrMissingRequestCannotLaunchAgain() {
        val confirmed = launchTask.copy(switchConfirmed = true)
        assertFalse(confirmed.copy(stage = ScanSwitchTask.STAGE_SCAN_LAUNCHED).canLaunchWith(runtime, 10))
        assertFalse(confirmed.copy(launch = null).canLaunchWith(runtime, 10))
        assertFalse(confirmed.copy(stage = ScanSwitchTask.STAGE_RETURNING).canLaunchWith(runtime, 10))
    }

    @Test
    fun aClosedConfirmationKeepsTheSelectedAccountForAShortRescanWindow() {
        val closed = task.copy(stage = ScanSwitchTask.STAGE_RESCAN, timestamp = 10_000L)
        assertTrue(closed.canResumeScan("10002", 10_000L))
        assertTrue(closed.canResumeScan("10002", 10_000L + ScanSwitchTask.RESCAN_WINDOW_MS))
        assertFalse(closed.canResumeScan("10002", 10_000L + ScanSwitchTask.RESCAN_WINDOW_MS + 1L))
        assertFalse(closed.canResumeScan("10002", 9_999L))
        assertFalse(closed.canResumeScan("10001", 10_000L))
        assertFalse(closed.canResumeScan("10003", 10_000L))
        assertFalse(task.canResumeScan("10002", 10_000L))
        assertFalse(closed.copy(originUin = "10002").canResumeScan("10002", 10_000L))
    }

    @Test
    fun aPendingRescanCannotAuthorizeAReturnOrALaunch() {
        val closed = task.copy(stage = ScanSwitchTask.STAGE_RESCAN, timestamp = 10_000L)
        assertFalse(closed.canReturnAfterSuccess("10002"))
        assertFalse(closed.canOfferReturn("10002"))
        assertFalse(closed.copy(launch = launchTask.launch, switchConfirmed = true)
            .canLaunchWith(runtime, 10))
        assertTrue(closed.sameFlow(task))
    }

    @Test
    fun aNewScanForTheSameAccountsCannotReuseAnOldCallback() {
        assertTrue(task.sameFlow(task.copy(stage = ScanSwitchTask.STAGE_PHONE_CONFIRMED)))
        assertFalse(task.sameFlow(task.copy(id = "flow-2")))
        assertFalse(task.sameFlow(task.copy(originUin = "10003")))
        assertFalse(task.sameFlow(task.copy(targetUin = "10003")))
    }
}
