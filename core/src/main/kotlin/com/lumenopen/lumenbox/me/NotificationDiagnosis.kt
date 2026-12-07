package com.lumenopen.lumenbox.me

import com.lumenopen.lumenbox.push.PushNotificationLevel

/**
 * The links a notification passes through before it reaches this phone, in the order it passes
 * them (`INV-2763`). 「为什么没收到」 shows one row per link.
 */
enum class NotificationStage {
    /** Whether the system lets this app show notifications at all. */
    SYSTEM_PERMISSION,

    /** Whether this phone holds a push token. */
    PUSH_TOKEN,

    /** Whether this installation has been told this phone's token and level. */
    TOLD_INSTALLATION,

    /** What the level is set to: nothing is sent when it is off. */
    LEVEL,

    /** Whether the clock is inside the quiet hours now. */
    QUIET_HOURS,

    /** Whether the system's focus mode lets it through. No API tells an app: this row cannot see. */
    FOCUS_MODE,

    /** Whether this installation can be reached now, for the telling and the pulling. */
    INSTALLATION_REACHABLE,
}

/** What a row says of its link (`INV-2763`): it passes, it is where the notification stops, or this app cannot see. */
enum class StageVerdict { PASSES, BLOCKED_HERE, CANNOT_SEE }

/** What can be done about a link that does not pass; [NONE] when there is nothing to do in this app. */
enum class StageFix {
    NONE,
    OPEN_SYSTEM_NOTIFICATION_SETTINGS,
    OPEN_FOCUS_SETTINGS,
    TELL_THE_INSTALLATION_AGAIN,
    TURN_THE_LEVEL_ON,
    END_QUIET_HOURS,
    CONNECT_TO_THE_INSTALLATION,
}

/** What this phone knows about each link, read before the rows are worked out. */
data class NotificationFacts(
    val systemPermissionGranted: Boolean,
    val pushTokenPresent: Boolean,
    val installationTold: Boolean,
    val level: PushNotificationLevel,
    /** Whether the clock is inside the quiet hours right now, when quiet hours are set. */
    val inQuietHoursNow: Boolean = false,
    val installationReachable: Boolean,
)

/** One row of 「为什么没收到」. */
data class StageReading(
    val stage: NotificationStage,
    val verdict: StageVerdict,
    val fix: StageFix,
)

object NotificationDiagnosis {
    /** Every link, in its order, each read on its own. */
    fun check(facts: NotificationFacts): List<StageReading> = listOf(
        reading(NotificationStage.SYSTEM_PERMISSION, facts.systemPermissionGranted, StageFix.OPEN_SYSTEM_NOTIFICATION_SETTINGS),
        reading(NotificationStage.PUSH_TOKEN, facts.pushTokenPresent, StageFix.NONE),
        reading(NotificationStage.TOLD_INSTALLATION, facts.installationTold, StageFix.TELL_THE_INSTALLATION_AGAIN),
        reading(NotificationStage.LEVEL, facts.level != PushNotificationLevel.OFF, StageFix.TURN_THE_LEVEL_ON),
        reading(NotificationStage.QUIET_HOURS, !facts.inQuietHoursNow, StageFix.END_QUIET_HOURS),
        // Nothing an app can ask the system: said as it is, and the way to the setting is given.
        StageReading(NotificationStage.FOCUS_MODE, StageVerdict.CANNOT_SEE, StageFix.OPEN_FOCUS_SETTINGS),
        reading(
            NotificationStage.INSTALLATION_REACHABLE,
            facts.installationReachable,
            StageFix.CONNECT_TO_THE_INSTALLATION,
        ),
    )

    /**
     * Where a notification stops: the first link that is blocked here. `null` when every link this
     * phone can see passes — the one it cannot see (focus mode) does not count as a stop.
     */
    fun stoppedAt(readings: List<StageReading>): StageReading? =
        readings.firstOrNull { it.verdict == StageVerdict.BLOCKED_HERE }

    private fun reading(stage: NotificationStage, passes: Boolean, fix: StageFix) =
        if (passes) {
            StageReading(stage, StageVerdict.PASSES, StageFix.NONE)
        } else {
            StageReading(stage, StageVerdict.BLOCKED_HERE, fix)
        }
}
