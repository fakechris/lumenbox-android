package com.lumenopen.lumenbox.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lumenopen.lumenbox.app.R

/**
 * 「我 › 外观」: where the app says how it looks and which language it speaks. Today that is the language alone —
 * it is the system's choice for this app, so the row leads to the system's settings; the app does not switch by
 * itself, as on the iPhone (`INV-2764`). Theme and text size join this card with `INV-2763`.
 */
@Composable
fun AppearanceSectionCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Card(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.appearance_title), style = MaterialTheme.typography.titleMedium)
            Row(
                // Each card stands inside a scrolling column: the row takes the click, not the scroll.
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("me-appearance-language")
                    .clickable { openLanguageSettings(context) },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.appearance_language), style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(R.string.appearance_language_self),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(stringResource(appearanceLanguageHintRes()), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * The sentence under the language row (`INV-2764`). Android 13 and later choose a language for this app alone;
 * before that the row opens the phone's own language list, which moves every app, and the sentence says so.
 */
@StringRes
internal fun appearanceLanguageHintRes(sdkInt: Int = Build.VERSION.SDK_INT): Int =
    if (sdkInt >= Build.VERSION_CODES.TIRAMISU) R.string.appearance_language_hint else R.string.appearance_language_hint_system

/** The system's page where the language is chosen; nothing happens if this phone has none to open. */
private fun openLanguageSettings(context: Context) {
    val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        // Android 13 and later: this app's own languages, one of the locales it declares.
        Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", context.packageName, null))
    } else {
        // Before that the app follows the system's languages.
        Intent(Settings.ACTION_LOCALE_SETTINGS)
    }
    runCatching { context.startActivity(intent) }
}
