package com.lumenopen.lumenbox.me

/** What happens to the app that may change whether it is covered (`INV-2763`). */
enum class AppLockEvent {
    /** The app was opened. */
    OPENED,

    /** The app went to the background. */
    WENT_TO_BACKGROUND,

    /** The app came back from the background. */
    CAME_BACK,

    /** The person unlocked it. */
    UNLOCKED,
}

/**
 * Whether the app is covered by the lock screen, and whether it is waiting to be unlocked
 * (`INV-2763`). Covered means a blank cover stands over everything, so the recent-tasks view shows
 * the cover and nothing else; waiting means the prompt is up.
 */
data class AppLockSnapshot(val covered: Boolean, val waiting: Boolean) {
    companion object {
        val OPEN = AppLockSnapshot(covered = false, waiting = false)
    }
}

/**
 * When the app lock covers the app (`INV-2763`). With the lock on: it covers the app from the
 * moment it is opened; going to the background covers it; coming back asks once, and it stays
 * covered until the person unlocks it. With the lock off nothing is ever covered.
 */
object AppLockPolicy {
    fun on(event: AppLockEvent, snapshot: AppLockSnapshot, lockEnabled: Boolean): AppLockSnapshot {
        if (!lockEnabled) return AppLockSnapshot.OPEN
        return when (event) {
            AppLockEvent.OPENED -> AppLockSnapshot(covered = true, waiting = true)
            // Covered at once, so the cover is what the system shows of the app behind it; nobody is asked in the background.
            AppLockEvent.WENT_TO_BACKGROUND -> AppLockSnapshot(covered = true, waiting = false)
            // Asked once per cover: coming back again while already waiting asks nothing more.
            AppLockEvent.CAME_BACK -> if (snapshot.covered) snapshot.copy(waiting = true) else snapshot
            AppLockEvent.UNLOCKED -> AppLockSnapshot.OPEN
        }
    }
}

/** How the app follows the system's light and dark (`INV-2763`). */
enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
}

/**
 * How large the app's text is, beside the system's own setting (`INV-2763`): the system's scale is
 * kept — this app's choice multiplies it and never replaces it.
 */
enum class TextSize(val factor: Float) {
    STANDARD(1.0f),
    LARGE(1.15f),
    EXTRA_LARGE(1.3f);

    /** The font scale this app lays its text out with, given the system's [systemFontScale]. */
    fun fontScale(systemFontScale: Float): Float = systemFontScale * factor
}
