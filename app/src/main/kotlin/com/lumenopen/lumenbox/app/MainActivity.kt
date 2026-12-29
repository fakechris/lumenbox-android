package com.lumenopen.lumenbox.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import com.lumenopen.lumenbox.app.health.showRecovery
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.ViewModelProvider
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.lumenopen.lumenbox.me.AppLockEvent
import com.lumenopen.lumenbox.app.security.LockCredentialAsker
import com.lumenopen.lumenbox.app.security.MeAppLockController
import com.lumenopen.lumenbox.app.security.StepUpBiometricGateway
import com.lumenopen.lumenbox.app.ui.MeAppearanceState
import com.lumenopen.lumenbox.app.ui.MeAppLockCover
import com.lumenopen.lumenbox.app.ui.MeTheme
import com.lumenopen.lumenbox.app.ui.MultiInstallationShell
import com.lumenopen.lumenbox.auth.matchesOAuthCallbackAddress
import com.lumenopen.lumenbox.push.DevicePushSyncCoordinator
import com.lumenopen.lumenbox.push.LumenBoxDeepLinkRouter
import com.lumenopen.lumenbox.push.OpenDeepLinkTarget
import com.lumenopen.lumenbox.session.OrganisationSessionCoordinator
import com.lumenopen.lumenbox.session.PersonalMacSessionCoordinator
import com.lumenopen.lumenbox.storage.InstallationStore
import kotlinx.coroutines.launch

private const val PAIR_OFFER_HANDLED = "pair_offer_handled"

class MainActivity : ComponentActivity() {
    private var pairOfferHandled = false

    internal val markdownSave by lazy { ViewModelProvider(this)[MarkdownDocumentSave::class.java] }
    private val createMarkdown = registerForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) {
        markdownSave.onDocument(it)
    }

    internal fun saveMarkdown(name: String, source: String) =
        markdownSave.start(name, source, createMarkdown::launch)

    /** The app lock's asking of the lock credential (INV-2763), on this activity's behalf. */
    private val lockCredential = LockCredentialAsker(this)
    private val stepUpCredential = LockCredentialAsker(this) {
        if (activityStarted) appLock.unlock()
    }

    private lateinit var lease: SessionRuntime.Lease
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

    private var recovering = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android can restore the original intent even in recovery. Save only the handled flag.
        pairOfferHandled = savedInstanceState?.getBoolean(PAIR_OFFER_HANDLED) == true
        recovering = showRecovery()
        if (recovering) return
        lease = SessionRuntime.acquire(applicationContext)
        val runtime = lease.runtime
        installationStore = runtime.store
        personalCoordinator = runtime.personal
        organisationCoordinator = runtime.organisation
        val stepUpGateway = runtime.signer?.let { StepUpBiometricGateway(it, stepUpCredential::askSystemCredential) }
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
                        organisationCoordinator.transportForOrganisation(connId, conn.connId)
                    null -> null
                }
            },
        )
        LumenBoxMessagingBridge.ensureNotificationChannel(applicationContext)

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
                val surface = MaterialTheme.colorScheme.surface
                SideEffect { updateSystemBars(surface) }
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

    @Suppress("DEPRECATION")
    private fun updateSystemBars(surface: Color) {
        val light = surface.luminance() > 0.5f
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = light
        controller.isAppearanceLightNavigationBars = light
        if (Build.VERSION.SDK_INT < 35) {
            window.statusBarColor = surface.toArgb()
            window.navigationBarColor = surface.toArgb()
        }
    }

    override fun onStart() {
        // Set before super.onStart() so an API 28 confirm-credential result delivered during
        // ON_START sees the activity as started.
        activityStarted = true
        super.onStart()
        if (recovering) return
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
        if (recovering) return super.onStop()
        activityStarted = false
        appLock.onEvent(AppLockEvent.WENT_TO_BACKGROUND)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (recovering) return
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
        if (recovering) return
        routeIncomingDeepLink(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::lease.isInitialized) lease.close()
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
