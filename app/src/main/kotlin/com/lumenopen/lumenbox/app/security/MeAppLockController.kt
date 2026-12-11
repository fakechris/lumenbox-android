package com.lumenopen.lumenbox.app.security

import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lumenopen.lumenbox.me.AppLockEvent
import com.lumenopen.lumenbox.me.AppLockPolicy
import com.lumenopen.lumenbox.me.AppLockSnapshot
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * The app lock as the 「我」 tab switches it and the activity drives it (`INV-2763`): a small
 * holder around [AppLockPolicy]. The activity reports [AppLockEvent.OPENED] when it is first
 * started, [AppLockEvent.WENT_TO_BACKGROUND] when it stops, [AppLockEvent.CAME_BACK] when it is
 * started again, and asks the lock credential once per cover through [shouldAskNow] — only a
 * success may call [unlock]. The choice is kept in `SharedPreferences`, so the app opens covered
 * again after a process death.
 */
class MeAppLockController(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Whether opening the app asks for the lock credential. */
    var lockEnabled by mutableStateOf(prefs.getBoolean(ENABLED_KEY, false))
        private set

    /** Whether the cover stands over the app now, and whether the credential is being asked. */
    var snapshot by mutableStateOf(AppLockSnapshot.OPEN)
        private set

    /** Whether this cover has had its one asking already. */
    private var askedForThisCover = false
    /**
     * The asking the activity owns — BiometricPrompt on API 29+, KeyguardManager confirm-credential
     * on API 28 — used by the 「我」 tab's switch before turning the lock on.
     */
    var askCredential: (suspend () -> Boolean)? = null

    /** Turns the lock on, after the caller has asked the lock credential once and it succeeded. */
    fun enable() {
        lockEnabled = true
        prefs.edit().putBoolean(ENABLED_KEY, true).apply()
    }

    /** Turns the lock off; whatever the cover was doing, it stops. */
    fun disable() {
        lockEnabled = false
        prefs.edit().putBoolean(ENABLED_KEY, false).apply()
        snapshot = AppLockSnapshot.OPEN
        askedForThisCover = false
    }

    /**
     * Takes the setting as it stands on this phone now. Each activity has a controller of its own,
     * and the lock is switched in the app's: a sheet that was away while that was done — the share
     * sheet, when the person went into the app from it (`INV-2276`) — would find its own stale
     * one on its return, and show what the lock should cover.
     */
    fun refresh(context: Context) {
        val on = lockIsOn(context)
        if (on == lockEnabled) return
        if (on) enable() else disable()
    }

    fun onEvent(event: AppLockEvent) {
        val before = snapshot
        snapshot = AppLockPolicy.on(event, snapshot, lockEnabled)
        // A new cover has not had its asking; a cover kept through the asking has.
        if (snapshot.covered && !before.covered) askedForThisCover = false
    }

    /**
     * Whether the app, being at the front again, has to ask the lock credential now: once per
     * cover. The caller marks it asked with [markAsked] and uncovers only on a success.
     */
    fun shouldAskNow(): Boolean = lockEnabled && snapshot.waiting && !askedForThisCover

    fun markAsked() {
        askedForThisCover = true
    }

    /** Clears the asked mark after a late verification landed in the background, so returning asks again. */
    fun askAgain() {
        askedForThisCover = false
    }

    fun unlock() {
        onEvent(AppLockEvent.UNLOCKED)
    }

    companion object {
        private const val PREFS_NAME = "me_app_lock"
        private const val ENABLED_KEY = "lockEnabled"

        /**
         * Whether the app lock is on, for what runs outside the activity: with it on, answering is
         * left to the app, which asks for the credential — a notification offers no button (`INV-2276`).
         */
        fun lockIsOn(context: Context): Boolean =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(ENABLED_KEY, false)
    }
}

/**
 * Asks the phone's lock credential once — fingerprint or screen lock, the way the step-up gateway
 * asks (`INV-2273`) — and answers whether it succeeded. Nothing to ask on a phone without a lock
 * credential: the 「我」 tab's switch refuses to turn on there in the first place. On Android 9
 * (API 28) there is no credential-taking prompt here; the activity asks through the KeyguardManager
 * instead, with its own activity-result launcher.
 */
suspend fun promptAppLockUnlock(context: Context): Boolean {
    if (context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure != true) return false
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
    return suspendCancellableCoroutine { continuation ->
        val cancellationSignal = CancellationSignal()
        continuation.invokeOnCancellation { cancellationSignal.cancel() }
        val executor = context.mainExecutor
        val builder = BiometricPrompt.Builder(context)
            .setTitle(context.getString(com.lumenopen.lumenbox.app.R.string.me_app_lock_prompt_title))
            .setSubtitle(context.getString(com.lumenopen.lumenbox.app.R.string.me_app_lock_prompt_subtitle))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            )
        } else {
            // Android 10: the credential is allowed by its own switch, and no negative button is
            // set — the system's own cancel stands there.
            @Suppress("DEPRECATION")
            builder.setDeviceCredentialAllowed(true)
        }
        builder.build().authenticate(
            cancellationSignal,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (continuation.context.isActive) continuation.resume(true)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (continuation.context.isActive) continuation.resume(false)
                }

                override fun onAuthenticationFailed() = Unit
            },
        )
    }
}
