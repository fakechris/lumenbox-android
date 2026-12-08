package com.lumenopen.lumenbox.me

import com.lumenopen.lumenbox.push.PushNotificationLevel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * 「为什么没收到」 (`INV-2763`): every link a notification passes through is read on its own, the
 * one it stops at is the first that is blocked, and the link no app can see says so.
 */
class NotificationDiagnosisTest {
    private val allPass = NotificationFacts(
        systemPermissionGranted = true,
        pushTokenPresent = true,
        installationTold = true,
        level = PushNotificationLevel.NEEDS_YOU_AND_COMPLETIONS,
        inQuietHoursNow = false,
        installationReachable = true,
    )

    private fun failing(stage: NotificationStage, facts: NotificationFacts = allPass): NotificationFacts = when (stage) {
        NotificationStage.SYSTEM_PERMISSION -> facts.copy(systemPermissionGranted = false)
        NotificationStage.PUSH_TOKEN -> facts.copy(pushTokenPresent = false)
        NotificationStage.TOLD_INSTALLATION -> facts.copy(installationTold = false)
        NotificationStage.LEVEL -> facts.copy(level = PushNotificationLevel.OFF)
        NotificationStage.QUIET_HOURS -> facts.copy(inQuietHoursNow = true)
        NotificationStage.FOCUS_MODE -> facts
        NotificationStage.INSTALLATION_REACHABLE -> facts.copy(installationReachable = false)
    }

    private val fixes = mapOf(
        NotificationStage.SYSTEM_PERMISSION to StageFix.OPEN_SYSTEM_NOTIFICATION_SETTINGS,
        NotificationStage.PUSH_TOKEN to StageFix.NONE,
        NotificationStage.TOLD_INSTALLATION to StageFix.TELL_THE_INSTALLATION_AGAIN,
        NotificationStage.LEVEL to StageFix.TURN_THE_LEVEL_ON,
        NotificationStage.QUIET_HOURS to StageFix.END_QUIET_HOURS,
        NotificationStage.FOCUS_MODE to StageFix.OPEN_FOCUS_SETTINGS,
        NotificationStage.INSTALLATION_REACHABLE to StageFix.CONNECT_TO_THE_INSTALLATION,
    )

    @Test
    fun `the links come in their order`() {
        assertEquals(NotificationStage.entries, NotificationDiagnosis.check(allPass).map { it.stage })
    }

    @Test
    fun `when everything passes, nothing is where it stops, and focus is still what it is`() {
        val readings = NotificationDiagnosis.check(allPass)

        readings.filter { it.stage != NotificationStage.FOCUS_MODE }.forEach {
            assertEquals(StageVerdict.PASSES, it.verdict, it.stage.name)
            assertEquals(StageFix.NONE, it.fix, it.stage.name)
        }
        assertEquals(StageReading(NotificationStage.FOCUS_MODE, StageVerdict.CANNOT_SEE, StageFix.OPEN_FOCUS_SETTINGS), readings.last { it.stage == NotificationStage.FOCUS_MODE })
        assertNull(NotificationDiagnosis.stoppedAt(readings))
    }

    @Test
    fun `each link, failing alone, is where it stops, with what can be done`() {
        val blocking = NotificationStage.entries - NotificationStage.FOCUS_MODE
        assertEquals(6, blocking.size)
        for (stage in blocking) {
            val readings = NotificationDiagnosis.check(failing(stage))
            val blocked = readings.filter { it.verdict == StageVerdict.BLOCKED_HERE }

            assertEquals(listOf(stage), blocked.map { it.stage }, "$stage alone is blocked")
            assertEquals(StageReading(stage, StageVerdict.BLOCKED_HERE, fixes.getValue(stage)), NotificationDiagnosis.stoppedAt(readings))
        }
    }

    @Test
    fun `it stops at the first link that is blocked, whichever else is blocked too`() {
        val readings = NotificationDiagnosis.check(allPass.copy(pushTokenPresent = false, level = PushNotificationLevel.OFF, installationReachable = false))

        assertEquals(
            listOf(NotificationStage.PUSH_TOKEN, NotificationStage.LEVEL, NotificationStage.INSTALLATION_REACHABLE),
            readings.filter { it.verdict == StageVerdict.BLOCKED_HERE }.map { it.stage },
        )
        assertEquals(NotificationStage.PUSH_TOKEN, NotificationDiagnosis.stoppedAt(readings)?.stage)

        val earlier = NotificationDiagnosis.check(allPass.copy(systemPermissionGranted = false, installationTold = false))
        assertEquals(NotificationStage.SYSTEM_PERMISSION, NotificationDiagnosis.stoppedAt(earlier)?.stage)
    }

    @Test
    fun `what passes has nothing to fix`() {
        val readings = NotificationDiagnosis.check(failing(NotificationStage.LEVEL))

        assertEquals(StageFix.NONE, readings.first { it.stage == NotificationStage.SYSTEM_PERMISSION }.fix)
        assertEquals(StageFix.TURN_THE_LEVEL_ON, readings.first { it.stage == NotificationStage.LEVEL }.fix)
    }
}
