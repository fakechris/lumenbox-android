package com.lumenopen.lumenbox.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.session.JoinState
import com.lumenopen.lumenbox.session.JoinWaiting

private val JoinState.title
    get() = when {
        this !is JoinState.Over -> R.string.join_waiting_title
        declined -> R.string.join_declined_title
        else -> R.string.join_over_title
    }

/**
 * The person asked to join an organisation, and this page goes on by itself once an Admin approves: it asks
 * the server for as long as it is in front.
 *
 * @param onClose back to what is behind the page, where the wait goes on; null on a phone with nothing behind it.
 */
@Composable
internal fun JoinWaitScreen(
    state: JoinState,
    joining: JoinWaiting,
    onClose: (() -> Unit)?,
    onSignInAgain: (origin: String) -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(joining, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { joining.whileShown() }
    }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OnboardingHeader(
            title = stringResource(state.title),
            onBack = { onClose?.invoke() },
            backEnabled = onClose != null,
        )
        when (state) {
            is JoinState.Waiting -> {
                CircularProgressIndicator(modifier = Modifier.padding(top = 32.dp).size(40.dp).testTag("join-waiting"))
                Paragraph(stringResource(R.string.join_waiting_message, state.organisationName))
                if (state.unreached) Paragraph(stringResource(R.string.join_unreached), Modifier.testTag("join-unreached"))
                TextButton(
                    onClick = {
                        joining.end()
                        onClose?.invoke()
                    },
                    modifier = Modifier.testTag("join-stop"),
                ) { Text(stringResource(R.string.join_stop)) }
            }
            is JoinState.Over -> {
                Paragraph(
                    stringResource(if (state.declined) R.string.join_declined_message else R.string.join_over_message),
                    Modifier.testTag("join-over"),
                )
                Button(
                    onClick = {
                        joining.end()
                        onSignInAgain(state.origin)
                    },
                    modifier = Modifier.testTag("join-sign-in-again"),
                ) { Text(stringResource(if (state.declined) R.string.join_ask_again else R.string.organisation_sign_in_retry_login)) }
                TextButton(
                    onClick = {
                        joining.end()
                        onClose?.invoke()
                    },
                ) { Text(stringResource(R.string.pairing_cancel)) }
            }
            is JoinState.LetIn -> CircularProgressIndicator()
        }
    }
}

@Composable
private fun Paragraph(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
}

/** An account asked for and not approved yet, among the accounts of this phone. */
@Composable
internal fun JoinWaitRow(state: JoinState, onOpen: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(vertical = 8.dp).testTag("me-joining")) {
        Text(state.organisationName, style = MaterialTheme.typography.bodyMedium)
        Text(
            stringResource(state.title),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Let in while another account was being used: asked before anything the person was doing is left. */
@Composable
internal fun LetInQuestion(organisationName: String, onSwitch: () -> Unit, onStay: () -> Unit) {
    AlertDialog(
        onDismissRequest = onStay,
        modifier = Modifier.testTag("join-let-in"),
        title = { Text(stringResource(R.string.join_let_in_title, organisationName)) },
        text = { Text(stringResource(R.string.join_let_in_message)) },
        confirmButton = {
            TextButton(onClick = onSwitch, modifier = Modifier.testTag("join-switch")) { Text(stringResource(R.string.join_switch)) }
        },
        dismissButton = { TextButton(onClick = onStay) { Text(stringResource(R.string.join_not_now)) } },
    )
}
