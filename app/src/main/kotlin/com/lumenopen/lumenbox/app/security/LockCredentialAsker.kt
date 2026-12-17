package com.lumenopen.lumenbox.app.security

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Android 9's asking: the system's own confirm-credential screen, to start for a result — `RESULT_OK`
 * when the credential was given. Null on a phone without a lock credential.
 */
@Suppress("DEPRECATION")
internal fun lockCredentialIntent(context: Context, title: String, subtitle: String): Intent? {
    val keyguard = context.getSystemService(KeyguardManager::class.java) ?: return null
    if (!keyguard.isDeviceSecure) return null
    return keyguard.createConfirmDeviceCredentialIntent(title, subtitle)
}

/**
 * Asks the phone's lock credential on an activity's behalf (`INV-2763`): the prompt on Android 10 and
 * later ([promptAppLockUnlock]), the system's confirm-credential screen on Android 9, answered through
 * the launcher this owns. The main activity asks it to uncover the app; the share sheet asks it before
 * it shows where a share may go (`INV-2276`). Made while the activity is being built, as a launcher must be.
 */
internal class LockCredentialAsker(
    private val activity: ComponentActivity,
    private val onCredentialConfirmed: () -> Unit = {},
) {
    private var answer: ((Boolean) -> Unit)? = null

    private val confirmCredential =
        activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val toAnswer = answer
            answer = null
            toAnswer?.invoke(result.resultCode == Activity.RESULT_OK)
        }

    /** Whether the credential was given. */
    suspend fun ask(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            promptAppLockUnlock(activity)
        } else {
            askSystemCredential(
                activity.getString(com.lumenopen.lumenbox.app.R.string.me_app_lock_prompt_title),
                activity.getString(com.lumenopen.lumenbox.app.R.string.me_app_lock_prompt_subtitle),
            )
        }

    suspend fun askSystemCredential(title: String, subtitle: String): Boolean =
        suspendCancellableCoroutine { continuation ->
            val intent = lockCredentialIntent(activity, title, subtitle)
            if (intent == null) {
                continuation.resume(false)
                return@suspendCancellableCoroutine
            }
            answer = { given ->
                if (continuation.isActive) {
                    if (given) onCredentialConfirmed()
                    continuation.resume(given)
                }
            }
            continuation.invokeOnCancellation { answer = null }
            confirmCredential.launch(intent)
        }
}
