package com.lumenopen.lumenbox.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lumenopen.lumenbox.app.R

@Composable
internal fun OnboardingHeader(title: String, onBack: () -> Unit, backEnabled: Boolean) {
    // The system's Back is this header's: without it, Back on pairing or sign-in left the app.
    BackHandler(enabled = backEnabled, onBack = onBack)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        OutlinedButton(onClick = onBack, enabled = backEnabled) {
            Text(stringResource(R.string.pairing_back), maxLines = 1, softWrap = false)
        }
    }
}
