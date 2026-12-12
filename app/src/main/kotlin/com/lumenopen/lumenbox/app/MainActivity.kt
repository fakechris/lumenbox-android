package com.lumenopen.lumenbox.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.lumenopen.lumenbox.me.AppLockEvent
import com.lumenopen.lumenbox.app.security.AndroidKeyStoreVault
import com.lumenopen.lumenbox.app.security.AndroidKeystoreStepUpSigner
import com.lumenopen.lumenbox.app.security.LockCredentialAsker
import com.lumenopen.lumenbox.app.security.MeAppLockController
import com.lumenopen.lumenbox.app.security.StepUpBiometricGateway
import com.lumenopen.lumenbox.app.ui.MeAppearanceState
import com.lumenopen.lumenbox.app.ui.MeAppLockCover
import com.lumenopen.lumenbox.app.ui.MeTheme
import com.lumenopen.lumenbox.app.ui.MultiInstallationShell
import com.lumenopen.lumenbox.auth.OrganisationTokenManager
import com.lumenopen.lumenbox.auth.PkceOAuthClient
import com.lumenopen.lumenbox.auth.matchesOAuthCallbackAddress
import com.lumenopen.lumenbox.push.DevicePushSyncCoordinator
import com.lumenopen.lumenbox.push.LumenBoxDeepLinkRouter
import com.lumenopen.lumenbox.push.OpenDeepLinkTarget
import com.lumenopen.lumenbox.relay.WebSocketRelayConnector
import com.lumenopen.lumenbox.session.OrganisationSessionCoordinator
import com.lumenopen.lumenbox.session.PersonalMacSessionCoordinator
import com.lumenopen.lumenbox.storage.InstallationStore
import java.io.File
import kotlinx.coroutines.launch

private const val PAIR_OFFER_HANDLED = "pair_offer_handled"

class MainActivity : ComponentActivity() {
    private var pairOfferHandled = false

    /** The app lock's asking of the lock credential (INV-2763), on this activity's behalf. */
    private val lockCredential = LockCredentialAsker(this)

    private lateinit var installationStore: InstallationStore
    private lateinit var personalCoordinator: PersonalMacSessionCoordinator
    private lateinit var organisationCoordinator: OrganisationSessionCoordinator
    private lateinit var pushSyncCoordinator: DevicePushSyncCoordinator
    private lateinit var appearanceState: MeAppearanceState

    /** The 「我」 tab's app lock (INV-2763); the cover stands over everything while it is covered. */
    internal lateinit var appLock: MeAppLockController
    private var appLockHasStartedOnce = false
    // Whether the activity is started: a late credential success after onStop uncovers nothing.
    private var activityStarted = false
    private var pendingPairUri by mutableStateOf<String?>(null)
    private var pendingOrganisationUri by mutableStateOf<String?>(null)
    private var pendingOAuthCallbackUri by mutableStateOf<String?>(null)
    private var pendingOpenTarget by mutableStateOf<OpenDeepLinkTarget?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val vault = AndroidKeyStoreVault(applicationContext)
        val lockDir = File(applicationContext.noBackupFilesDir, "locks")

        installationStore = AppInstallationStore.get(applicationContext)
        val connector = WebSocketRelayConnector(
            lanDiscovery = NsdLanDiscoveryProvider(applicationContext),
        )
        // Made before the coordinators: the step-up key is registered with the device at its pairing or sign-in.
        val stepUpSigner = runCatching { AndroidKeystoreStepUpSigner() }.getOrNull()
        personalCoordinator = PersonalMacSessionCoordinator(
            store = installationStore,
            connector = connector,
            vault = vault,
            lockDirectory = lockDir,
            stepUpSigner = stepUpSigner,
        )

        val oauthClient = PkceOAuthClient(
            configuredRedirectUri = BuildConfig.ORGANISATION_OAUTH_REDIRECT,
            unauthenticatedRoundTrip = { baseOrigin, req ->
                val headers = LinkedHashMap(req.headers)
                req.idempotencyKey?.let { headers["Idempotency-Key"] = it }
                OrganisationSessionCoordinator.defaultHttpsRoundTrip(baseOrigin, req, headers)
            },
        )
        val tokenManager = OrganisationTokenManager(
            store = installationStore,
            vault = vault,
            lockDirectory = lockDir,
            refreshRoundTrip = { baseOrigin, req ->
                val headers = LinkedHashMap(req.headers)
                req.idempotencyKey?.let { headers["Idempotency-Key"] = it }
                OrganisationSessionCoordinator.defaultHttpsRoundTrip(baseOrigin, req, headers)
            },
        )
        val stepUpGateway = stepUpSigner?.let { StepUpBiometricGateway(it) }
        organisationCoordinator = OrganisationSessionCoordinator(
            store = installationStore,
            vault = vault,
            oauthClient = oauthClient,
            tokenManager = tokenManager,
            stepUpSigner = stepUpSigner,
        )
        pushSyncCoordinator = AppPushProvider.coordinator(
            context = applicationContext,
            store = installationStore,
            transportForConnection = { connId ->
                val conn = installationStore.findById(connId)
                when (conn?.kind) {
                    com.lumenopen.lumenbox.storage.InstallationConnection.Kind.PERSONAL_MAC ->
                        if (AppPushProvider.personalWakeSupported) personalCoordinator.activePairedDeviceTransport(conn.connId)
                        else personalCoordinator.activeApiTransport()
                    com.lumenopen.lumenbox.storage.InstallationConnection.Kind.ORGANISATION ->
                        organisationCoordinator.transportForOrganisation(connId)
                    null -> null
                }
            },
        )
        LumenBoxMessagingBridge.ensureNotificationChannel(applicationContext)

        // Android may restore the original launch intent after process death. Never save its secret.
        pairOfferHandled = savedInstanceState?.getBoolean(PAIR_OFFER_HANDLED) == true
        if (!pairOfferHandled) routeIncomingDeepLink(intent)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { personalCoordinator.maintainConnection() }
        }

        // The 「我」 tab's appearance choice (INV-2763): held here so a chip's tap lays the activity
        // out again at once, and kept in SharedPreferences so it survives a restart.
        appearanceState = MeAppearanceState(applicationContext)
        // And its app lock, driven by this activity's own going and coming (INV-2763).
        appLock = MeAppLockController(applicationContext)
        // The 「我」 tab's switch asks through the activity — including API 28's KeyguardManager fallback.
        appLock.askCredential = { askLockCredential() }

        setContent {
            MeTheme(appearanceState) {
                Box(modifier = Modifier.fillMaxSize()) {
                    MultiInstallationShell(
                        store = installationStore,
                        personalCoordinator = personalCoordinator,
                        organisationCoordinator = organisationCoordinator,
                        pushSyncCoordinator = pushSyncCoordinator,
                        stepUpGateway = stepUpGateway,
                        appearanceState = appearanceState,
                        appLock = appLock,
                        pendingDeepLinkPairUri = pendingPairUri,
                        onConsumeDeepLinkPairUri = { pendingPairUri = null },
                        onPairOfferHandled = { uri ->
                            if (intent?.dataString == uri) pairOfferHandled = true
                        },
                        pendingOAuthCallbackUri = pendingOAuthCallbackUri,
                        onConsumeOAuthCallbackUri = { pendingOAuthCallbackUri = null },
                        pendingOpenDeepLinkTarget = pendingOpenTarget,
                        onConsumeOpenDeepLinkTarget = { pendingOpenTarget = null },
                        pendingExternalOrganisationUri = pendingOrganisationUri,
                        onConsumeExternalOrganisationUri = { pendingOrganisationUri = null },
                    )
                    // The cover stands over the shell while the lock holds it; unlocking asks the
                    // credential and uncovers only on a success.
                    MeAppLockCover(controller = appLock, onUnlocked = { askAppLockCredential() })
                }
            }
        }
    }

    override fun onStart() {
        // Set before super.onStart() so an API 28 confirm-credential result delivered during
        // ON_START sees the activity as started.
        activityStarted = true
        super.onStart()
        // The first start covers the app at once (the person has not seen anything yet); a start
        // after the background is a coming back, and it asks once.
        appLock.onEvent(
            if (appLockHasStartedOnce) {
                AppLockEvent.CAME_BACK
            } else {
                appLockHasStartedOnce = true
                AppLockEvent.OPENED
            },
        )
    }

    override fun onStop() {
        activityStarted = false
        appLock.onEvent(AppLockEvent.WENT_TO_BACKGROUND)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        // Coming back asks once per cover: here, where the app is really at the front again.
        if (appLock.shouldAskNow()) {
            appLock.markAsked()
            askAppLockCredential()
        }
    }

    /** Asks the lock credential once; only a success while started uncovers the app. */
    private fun askAppLockCredential() {
        lifecycleScope.launch {
            if (!askLockCredential()) return@launch
            // A success that lands after onStop uncovers nothing: keep the cover and ask again on return.
            if (activityStarted) appLock.unlock() else appLock.askAgain()
        }
    }

    /** Single credential prompt path for both unlock and enabling app lock (API 28 included). */
    private suspend fun askLockCredential(): Boolean = lockCredential.ask()

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(PAIR_OFFER_HANDLED, pairOfferHandled)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pairOfferHandled = false
        setIntent(intent)
        routeIncomingDeepLink(intent)
    }

    override fun onDestroy() {
        if (::personalCoordinator.isInitialized) {
            personalCoordinator.closeActiveSession()
        }
        super.onDestroy()
    }

    private fun routeIncomingDeepLink(intent: Intent?) {
        val data = intent?.data ?: return
        if (intent.action == Intent.ACTION_VIEW &&
            matchesOAuthCallbackAddress(data.toString(), BuildConfig.ORGANISATION_OAUTH_REDIRECT)
        ) {
            if (organisationOAuthLinkIsVerified(this)) pendingOAuthCallbackUri = data.toString()
            return
        }
        if (!data.scheme.equals("lumenbox", ignoreCase = true)) return
        when (data.host?.lowercase()) {
            "pair" -> {
                val fragmentKeys = data.encodedFragment.orEmpty().split('&')
                    .map { Uri.decode(it.substringBefore('=')).lowercase() }
                if (fragmentKeys.any { it == "server" || it == "code" }) {
                    pendingOrganisationUri = data.toString()
                } else {
                    pendingPairUri = data.toString()
                }
            }
            "org" -> pendingOrganisationUri = data.toString()
            "open" -> {
                LumenBoxDeepLinkRouter.parseOpenUri(data.toString())?.let { target ->
                    pendingOpenTarget = target
                }
            }
        }
    }
}
