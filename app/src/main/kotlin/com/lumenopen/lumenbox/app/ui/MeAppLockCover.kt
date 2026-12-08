package com.lumenopen.lumenbox.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.security.MeAppLockController

/**
 * The cover the app lock stands over everything (`INV-2763`): the app's name and a way to unlock,
 * nothing else. It is a window of its own, created when the app is covered — so it sits above
 * every dialog window the app already had open (`WorkDetailDialog`, unpair confirmation, etc.),
 * keeping their state composed underneath while neither visible nor reachable until unlocked.
 *
 * While the lock is enabled at all, the activity window carries `FLAG_SECURE` so the Recents
 * snapshot cannot capture unlocked content when the app leaves the foreground.
 */
@Composable
fun MeAppLockCover(
    controller: MeAppLockController,
    onUnlocked: () -> Unit,
) {
    val context = LocalContext.current
    val lockEnabled = controller.lockEnabled
    DisposableEffect(context, lockEnabled) {
        val window = context.findActivityWindow()
        val hadSecureBefore = window != null &&
            (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        if (lockEnabled) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        // Clear only when this effect turned FLAG_SECURE on; a secret sheet keeps its own.
        onDispose { if (lockEnabled && !hadSecureBefore) window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    if (!controller.snapshot.covered) return
    Dialog(
        // Nothing dismisses it but a success: not the back button, not a touch beside it.
        onDismissRequest = {},
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            securePolicy = SecureFlagPolicy.SecureOn,
        ),
    ) {
        Surface(modifier = Modifier.fillMaxSize().testTag("me-app-lock-cover")) {
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium)
                Button(
                    onClick = onUnlocked,
                    modifier = Modifier.padding(top = 16.dp).testTag("me-app-lock-unlock"),
                ) {
                    Text(stringResource(R.string.me_app_lock_unlock))
                }
            }
        }
    }
}

/** The activity's window this composition stands in, or none when there is not one. */
private tailrec fun Context.findActivityWindow(): android.view.Window? = when (this) {
    is Activity -> window
    is ContextWrapper -> baseContext.findActivityWindow()
    else -> null
}
