package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.app.health.End
import com.lumenopen.lumenbox.app.health.journeyEnd
import com.lumenopen.lumenbox.app.health.loginJourney
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lumenopen.lumenbox.app.BuildConfig
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.organisationOAuthLinkIsVerified
import com.lumenopen.lumenbox.app.words.label
import com.lumenopen.lumenbox.app.words.text
import com.lumenopen.lumenbox.session.OrganisationDiscoveryError
import com.lumenopen.lumenbox.session.OrganisationOnboardingState
import com.lumenopen.lumenbox.session.OrganisationSessionCoordinator
import kotlinx.coroutines.launch

/**
 * Organisation server discovery + AndroidX Custom Tabs OAuth 2.0 + PKCE (`S256`) sign-in screen
 * (`docs/106 §4.2–4.3`, `docs/109`, `docs/110 §4`, INV-2255).
 */
@Composable
fun OrganisationSignInScreen(
    state: OrganisationOnboardingState,
    coordinator: OrganisationSessionCoordinator,
    onClose: () -> Unit,
    initialServerUrl: String? = null,
) {
    val context = LocalContext.current
    val login = loginJourney()
    val scope = rememberCoroutineScope()
    var serverUrlInput by remember { mutableStateOf(initialServerUrl.orEmpty()) }
    var launchError by remember { mutableStateOf<String?>(null) }
    var showDiscoveryScanner by remember { mutableStateOf(false) }
    var serverAddressConfirmed by remember(initialServerUrl) { mutableStateOf(initialServerUrl != null) }
    val browserLaunchError = stringResource(R.string.organisation_sign_in_browser_error)
    val unverifiedLinkError = stringResource(R.string.sign_in_oauth_link_unverified)
    val browserRetryError = stringResource(R.string.organisation_sign_in_browser_retry_error)

    val isBusy = state is OrganisationOnboardingState.Discovering ||
        state is OrganisationOnboardingState.ExchangingCode

    if (showDiscoveryScanner) {
        OrganisationDiscoveryQrScannerDialog(
            onCancel = {
                login?.finish(End.CANCELLED)
                showDiscoveryScanner = false
            },
            onContinue = { serverUrl ->
                coordinator.resetOnboarding()
                serverUrlInput = serverUrl
                launchError = null
                serverAddressConfirmed = true
                showDiscoveryScanner = false
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OnboardingHeader(
            title = stringResource(R.string.organisation_sign_in_title),
            onBack = {
                coordinator.resetOnboarding()
                onClose()
            },
            backEnabled = !isBusy,
        )

        Text(
            stringResource(R.string.organisation_sign_in_instructions),
            style = MaterialTheme.typography.bodyMedium,
        )

        if (serverAddressConfirmed) {
            Text(stringResource(R.string.organisation_discovery_prefilled))
        }

        OutlinedTextField(
            value = serverUrlInput,
            onValueChange = {
                serverUrlInput = it
                launchError = null
                serverAddressConfirmed = false
            },
            label = { Text(stringResource(R.string.organisation_sign_in_server_address)) },
            placeholder = { Text(stringResource(R.string.organisation_sign_in_server_placeholder)) },
            singleLine = true,
            enabled = !isBusy,
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedButton(
            onClick = {
                login?.begin()
                showDiscoveryScanner = true
            },
            enabled = !isBusy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.organisation_discovery_scan_qr))
        }

        Button(
            onClick = {
                launchError = null
                scope.launch {
                    val attempt = login?.begin()
                    runCatching { coordinator.discoverProviders(serverUrlInput) }
                        .onFailure { login?.finish(it.journeyEnd(), attempt) }
                }
            },
            enabled = !isBusy && serverUrlInput.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(
                if (state is OrganisationOnboardingState.DiscoveryFailed || state is OrganisationOnboardingState.Failed)
                    R.string.organisation_discovery_retry else R.string.organisation_discovery_start
            ))
        }

        val errorText = when (state) {
            is OrganisationOnboardingState.DiscoveryFailed -> stringResource(when (state.error) {
                OrganisationDiscoveryError.Address -> R.string.organisation_discovery_address
                OrganisationDiscoveryError.Server -> R.string.organisation_discovery_server
                OrganisationDiscoveryError.AccessDenied -> R.string.organisation_discovery_denied
                OrganisationDiscoveryError.MissingEndpoint -> R.string.organisation_discovery_missing
                OrganisationDiscoveryError.Providers -> R.string.organisation_discovery_providers
                OrganisationDiscoveryError.Certificate -> R.string.organisation_discovery_certificate
                OrganisationDiscoveryError.Network -> R.string.organisation_discovery_network
                OrganisationDiscoveryError.Other -> R.string.organisation_discovery_other
            })
            OrganisationOnboardingState.LoginRequestExpired ->
                stringResource(R.string.organisation_sign_in_login_expired)
            is OrganisationOnboardingState.Failed -> launchError
                ?: (state.problem?.text(argument = state.argument, httpStatus = state.httpStatus)
                    ?: stringResource(R.string.organisation_sign_in_failed))
            else -> launchError
        }
        if (!errorText.isNullOrBlank()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = errorText,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        when (state) {
            OrganisationOnboardingState.Idle -> Unit

            is OrganisationOnboardingState.Discovering -> {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(8.dp),
                ) {
                    CircularProgressIndicator()
                    Text(stringResource(R.string.organisation_sign_in_discovering, state.serverUrl))
                }
            }

            is OrganisationOnboardingState.ProvidersReady -> {
                // The contract's `Installation` names the mode and nothing else: the origin is the name.
                val orgName = state.discovery.normalizedOrigin
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            stringResource(R.string.organisation_sign_in_identified, orgName),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            stringResource(R.string.organisation_sign_in_provider_prompt),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        for (provider in state.discovery.providers) {
                            Button(
                                onClick = {
                                    launchError = null
                                    scope.launch {
                                        val attempt = login?.begin()
                                        if (!organisationOAuthLinkIsVerified(context)) {
                                            login?.finish(End.UNAVAILABLE)
                                            launchError = unverifiedLinkError
                                            return@launch
                                        }
                                        val authUrl = runCatching {
                                            coordinator.beginCustomTabsSignIn(
                                                discovery = state.discovery,
                                                providerId = provider.id,
                                            )
                                        }.getOrElse {
                                            login?.finish(it.journeyEnd(), attempt)
                                            return@launch
                                        }
                                        runCatching {
                                            val customTabs = CustomTabsIntent.Builder()
                                                .setShareState(CustomTabsIntent.SHARE_STATE_OFF)
                                                .build()
                                            customTabs.launchUrl(context, Uri.parse(authUrl))
                                        }.onFailure {
                                            login?.finish(End.UNAVAILABLE)
                                            launchError = browserLaunchError
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(R.string.organisation_sign_in_provider_button, provider.label()))
                            }
                        }
                    }
                }
            }

            is OrganisationOnboardingState.AwaitingBrowserCallback -> {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string.organisation_sign_in_waiting_callback,
                                state.pending.organisationDisplayName,
                            ),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            stringResource(R.string.organisation_sign_in_callback_instructions),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedButton(
                            onClick = {
                                launchError = null
                                login?.finish(End.ABANDONED)
                                login?.begin()
                                if (state.pending.redirectUri != BuildConfig.ORGANISATION_OAUTH_REDIRECT) {
                                    coordinator.resetOnboarding()
                                    login?.finish(End.UNAVAILABLE)
                                    launchError = browserRetryError
                                } else if (!organisationOAuthLinkIsVerified(context)) {
                                    login?.finish(End.UNAVAILABLE)
                                    launchError = unverifiedLinkError
                                } else {
                                    runCatching {
                                        CustomTabsIntent.Builder()
                                            .setShareState(CustomTabsIntent.SHARE_STATE_OFF)
                                            .build()
                                            .launchUrl(context, Uri.parse(state.pending.authorizationUrl))
                                    }.onFailure {
                                        login?.finish(End.UNAVAILABLE)
                                        launchError = browserRetryError
                                    }
                                }
                            },
                        ) {
                            Text(stringResource(R.string.organisation_sign_in_reopen_authorization))
                        }
                    }
                }
            }

            is OrganisationOnboardingState.ExchangingCode -> {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(8.dp),
                ) {
                    CircularProgressIndicator()
                    Text(
                        stringResource(R.string.organisation_sign_in_exchanging, state.organisationName),
                    )
                }
            }

            is OrganisationOnboardingState.AskedToJoin -> {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(R.string.organisation_sign_in_join_pending),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Text(
                            stringResource(
                                R.string.organisation_sign_in_join_organisation,
                                state.organisationName,
                                state.serverOrigin,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Text(
                            state.message ?: stringResource(R.string.sign_in_asked_to_join_default),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        state.requestId?.let { reqId ->
                            Text(
                                stringResource(R.string.organisation_sign_in_request_id, reqId),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                serverUrlInput = state.serverOrigin
                                scope.launch {
                                    runCatching { coordinator.discoverProviders(state.serverOrigin) }
                                }
                            },
                        ) {
                            Text(stringResource(R.string.organisation_sign_in_check_activation))
                        }
                    }
                }
            }

            is OrganisationOnboardingState.Failed, is OrganisationOnboardingState.DiscoveryFailed -> Unit
            OrganisationOnboardingState.LoginRequestExpired -> OutlinedButton(
                onClick = {
                    launchError = null
                    coordinator.resetOnboarding()
                },
            ) {
                Text(stringResource(R.string.organisation_sign_in_retry_login))
            }
        }
    }
}
