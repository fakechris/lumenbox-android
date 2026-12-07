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
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.security.MeAppLockController

/**
 * The cover the app lock stands over everything (`INV-2763`): the app's name and a way to unlock,
 * nothing else. While it stands the window is `FLAG_SECURE`, so the recent-tasks view shows the
 * cover and never what is under it. Unlocking is the activity's doing — it asks the lock
 * credential and calls [onUnlocked] only on a success.
 */
@Composable
fun MeAppLockCover(
    controller: MeAppLockController,
    onUnlocked: () -> Unit,
) {
    val context = LocalContext.current
    if (!controller.snapshot.covered) return
    DisposableEffect(context) {
        val window = context.findActivityWindow()
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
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

/** The activity's window this composition stands in, or none when there is not one. */
private tailrec fun Context.findActivityWindow(): android.view.Window? = when (this) {
    is Activity -> window
    is ContextWrapper -> baseContext.findActivityWindow()
    else -> null
}
