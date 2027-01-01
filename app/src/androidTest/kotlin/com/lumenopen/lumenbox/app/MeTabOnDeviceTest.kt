package com.lumenopen.lumenbox.app

import android.Manifest
import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.app.security.AndroidKeyStoreVault
import com.lumenopen.lumenbox.app.security.MeAppLockController
import com.lumenopen.lumenbox.app.ui.InstallationContext
import com.lumenopen.lumenbox.app.ui.InstallationPane
import com.lumenopen.lumenbox.app.ui.MeAppearanceState
import com.lumenopen.lumenbox.app.ui.MeDiagnostics
import com.lumenopen.lumenbox.app.ui.PushPreferencesSectionCard
import com.lumenopen.lumenbox.auth.OrganisationTokenManager
import com.lumenopen.lumenbox.auth.PkceOAuthClient
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.conversation.LightManagementCoordinator
import com.lumenopen.lumenbox.desktop.ReadOnlyDesktopSessionCoordinator
import com.lumenopen.lumenbox.generated.models.AgentPage
import com.lumenopen.lumenbox.generated.models.ConversationPage
import com.lumenopen.lumenbox.generated.models.InboxPage
import com.lumenopen.lumenbox.generated.models.WorkPage
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.me.AppLockEvent
import com.lumenopen.lumenbox.push.DevicePushSyncCoordinator
import com.lumenopen.lumenbox.push.PushGatewayClient
import com.lumenopen.lumenbox.push.PushNotificationLevel
import com.lumenopen.lumenbox.relay.TransportPathMode
import com.lumenopen.lumenbox.session.OrganisationSessionCoordinator
import com.lumenopen.lumenbox.session.PairedDeviceSummary
import com.lumenopen.lumenbox.session.PersonalMacSessionState
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationPresence
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import com.lumenopen.lumenbox.app.ui.ConversationComposerAttachmentDrafts
import kotlinx.coroutines.runBlocking
import androidx.compose.ui.test.assertTextEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The 「我」 tab on a device (`INV-2763`): the sections stand for an organisation and for a
 * personal Mac alike, the push preferences card is reachable from 我 and its chips still write the
 * preference, the connection sentence tells the statuses apart, 「为什么没收到通知」 shows where the
 * notification stops and what this app cannot see, the cover of the app lock follows its
 * controller (driven directly — no real lifecycle timing), and the diagnostics bundle names no
 * installation. The store is seeded and a transport answers as the contract says, exactly as
 * `RosterOnDeviceTest` does; labels are checked using the current app language.
 */
@RunWith(AndroidJUnit4::class)
class MeTabOnDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private fun targetContext(): Context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun seedOrgStore(tmpDir: File, id: String, name: String, host: String): InstallationStore {
        val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
        store.addConnection(
            InstallationConnection(
                id = id,
                connId = "c_$id",
                kind = InstallationConnection.Kind.ORGANISATION,
                displayName = name,
                serverOriginOrRelayUrl = "https://$host.example",
            ),
        )
        return store
    }

    /** The organisation coordinator, built as the activity builds its own one. */
    private fun orgCoordinator(context: Context, store: InstallationStore): OrganisationSessionCoordinator {
        val vault = AndroidKeyStoreVault(context)
        val lockDir = File(context.noBackupFilesDir, "locks")
        val oauthClient = PkceOAuthClient(
            unauthenticatedRoundTrip = { baseOrigin, req ->
                val headers = LinkedHashMap(req.headers)
                req.idempotencyKey?.let { headers["Idempotency-Key"] = it }
                OrganisationSessionCoordinator.defaultHttpsRoundTrip(baseOrigin, req, headers)
            },
        )
        val tokenManager = OrganisationTokenManager(
            store = store,
            vault = vault,
            lockDirectory = lockDir,
            refreshRoundTrip = { baseOrigin, req ->
                val headers = LinkedHashMap(req.headers)
                req.idempotencyKey?.let { headers["Idempotency-Key"] = it }
                OrganisationSessionCoordinator.defaultHttpsRoundTrip(baseOrigin, req, headers)
            },
        )
        return OrganisationSessionCoordinator(
            store = store,
            vault = vault,
            oauthClient = oauthClient,
            tokenManager = tokenManager,
        )
    }

    private fun quietTransport(): ApiTransport = ApiTransport { request ->
        val body = when {
            request.path.startsWith("/api/v1/inbox") ->
                LumenBoxJson.default.encodeToString(InboxPage.serializer(), InboxPage(items = emptyList()))
            request.path.startsWith("/api/v1/agents") ->
                LumenBoxJson.default.encodeToString(AgentPage.serializer(), AgentPage(items = emptyList()))
            request.path.startsWith("/api/v1/conversations") ->
                LumenBoxJson.default.encodeToString(
                    ConversationPage.serializer(),
                    ConversationPage(items = emptyList()),
                )
            request.path.startsWith("/api/v1/work") ->
                LumenBoxJson.default.encodeToString(WorkPage.serializer(), WorkPage(items = emptyList()))
            else -> "{}"
        }
        TransportResponse(200, mapOf("etag" to "\"etag-me\""), body.toByteArray(StandardCharsets.UTF_8))
    }

    private fun composeMePane(
        store: InstallationStore,
        connectionId: String,
        installation: InstallationContext,
        pushSyncCoordinator: DevicePushSyncCoordinator?,
        onLeave: (String) -> Unit = {},
        drafts: ConversationComposerAttachmentDrafts = ConversationComposerAttachmentDrafts(connectionId),
    ) {
        val appContext = targetContext()
        val inboxCoordinator = NeedsYouInboxCoordinator(
            connectionId = connectionId,
            store = store,
            transportProvider = { quietTransport() },
        )
        val conversationCoordinator = ConversationAndBoardCoordinator(
            connectionId = connectionId,
            store = store,
            transportProvider = { quietTransport() },
        )
        val lightManagementCoordinator = LightManagementCoordinator(
            connectionId = connectionId,
            store = store,
            transportProvider = { quietTransport() },
        )
        val desktopCoordinator = ReadOnlyDesktopSessionCoordinator(
            connectionId = connectionId,
            store = store,
            transportProvider = { quietTransport() },
            streamOpenerProvider = { null },
        )
        composeRule.runOnUiThread {
            composeRule.activity.setContent {
                MaterialTheme {
                    val projections by store.projections.collectAsState()
                    InstallationPane(
                        installationId = connectionId,
                        installationName = "Me Pane",
                        store = store,
                        projections = projections,
                        installation = installation,
                        inboxCoordinator = inboxCoordinator,
                        conversationCoordinator = conversationCoordinator,
                        lightManagementCoordinator = lightManagementCoordinator,
                        desktopCoordinator = desktopCoordinator,
                        pushSyncCoordinator = pushSyncCoordinator,
                        routedOpenTarget = null,
                        onConsumeRoutedOpenTarget = {},
                        onImmersiveConversationChanged = {},
                        onOpenNeedsYouEntry = {},
                        onMeLeave = onLeave,
                        composerAttachmentDrafts = drafts,
                        appearanceState = MeAppearanceState(appContext),
                        appLock = MeAppLockController(appContext),
                    )
                }
            }
        }
        // The tab stands at the bottom bar on any screen; 我 opens the screen the sections fill.
        composeRule.onNodeWithTag("shell-tab-me").performClick()
    }

    private fun awaitTag(tag: String) = composeRule.waitUntil(5_000) {
        composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }

    private fun orgInstallation(store: InstallationStore, coordinator: OrganisationSessionCoordinator) =
        InstallationContext.Organisation(
            projection = store.projections.value.first(),
            coordinator = coordinator,
            onAccessRemoved = {},
        )

    private fun theSectionsStand() {
        composeRule.onNodeWithTag("me-section-installations").performScrollTo().assertExists()
        composeRule.onNodeWithTag("me-section-notifications").performScrollTo().assertExists()
        composeRule.onNodeWithTag("me-section-troubleshooting").performScrollTo().assertExists()
        composeRule.onNodeWithTag("me-section-appearance").performScrollTo().assertExists()
        composeRule.onNodeWithTag("me-section-security").performScrollTo().assertExists()
        composeRule.onNodeWithTag("me-section-devices").performScrollTo().assertExists()
    }

    @Test
    fun aTapOnAnAccountSwitchesAndLeavingAnyIsAskedFirst() {
        val tmpDir = Files.createTempDirectory("lumenbox-me-switch").toFile()
        val store = seedOrgStore(tmpDir, "org-me", "Me Corp", "me-host")
        val org = orgInstallation(store, orgCoordinator(targetContext(), store))
        store.addConnection(
            InstallationConnection(
                id = "mac-me",
                connId = "c_mac-me",
                kind = InstallationConnection.Kind.PERSONAL_MAC,
                displayName = "Me Mac",
                serverOriginOrRelayUrl = "wss://relay.example/mac",
            ),
        )
        store.selectActiveInstallation("org-me")
        // One message waits to go, and a conversation holds half a sentence.
        runBlocking {
            ConversationAndBoardCoordinator("org-me", store, { null }).sendMessageWithAttachments("chat", "Waiting")
        }
        val drafts = ConversationComposerAttachmentDrafts("org-me").apply { keep("chat", words = true, files = false) }
        val left = mutableListOf<String>()
        composeMePane(store, "org-me", org, null, onLeave = { left += it }, drafts = drafts)
        fun words(id: Int, vararg of: Any) = composeRule.activity.getString(id, *of)
        val current = composeRule.onNodeWithTag("me-installation-row-org-me")
        val other = composeRule.onNodeWithTag("me-installation-row-mac-me")
        current.assertIsSelected().assertHasNoClickAction()
        other.assertHasClickAction()

        // Another account is left from its own row, a Mac by its own word; nothing was written there.
        composeRule.onNodeWithTag("me-more-org-me").assertDoesNotExist()
        composeRule.onNodeWithTag("me-more-mac-me").performScrollTo().performClick()
        composeRule.onNodeWithTag("me-remove-mac-me").performClick()
        awaitTag("leave-account")
        composeRule.onNodeWithText(words(R.string.me_leave_mac_title, "Me Mac")).assertIsDisplayed()
        composeRule.onNodeWithText(words(R.string.me_leave_mac_message)).assertIsDisplayed()
        composeRule.onNodeWithTag("leave-account-unsent").assertDoesNotExist()
        composeRule.onNodeWithText(words(R.string.pairing_cancel)).performClick()
        composeRule.runOnIdle { assertEquals(emptyList<String>(), left) }

        // The account shown is left at the foot of the page, and both unsent things are counted.
        composeRule.onNodeWithTag("me-sign-out").performScrollTo()
            .assertTextEquals(words(R.string.me_leave_org, "Me Corp")).performClick()
        awaitTag("leave-account")
        composeRule.onNodeWithText(words(R.string.me_leave_org_title, "Me Corp")).assertIsDisplayed()
        composeRule.onNodeWithTag("leave-account-unsent").assertTextEquals(words(R.string.me_leave_unsent, 2))
        composeRule.runOnIdle { assertEquals(emptyList<String>(), left) }
        composeRule.onNodeWithTag("leave-account-confirm").performClick()
        composeRule.onNodeWithTag("leave-account").assertDoesNotExist()
        composeRule.runOnIdle {
            assertEquals(listOf("org-me"), left)
            assertEquals("org-me", store.activeInstallationId.value)
        }
        other.performScrollTo().performClick()
        composeRule.runOnIdle {
            assertEquals("mac-me", store.activeInstallationId.value)
            assertEquals(2, store.listConnections().size)
        }
    }

    @Test
    fun theSectionsStandForAnOrganisation() {
        val context = targetContext()
        val tmpDir = Files.createTempDirectory("lumenbox-me-org").toFile()
        val store = seedOrgStore(tmpDir, "org-me", "Me Corp", "me-host")
        composeMePane(
            store = store,
            connectionId = "org-me",
            installation = orgInstallation(store, orgCoordinator(context, store)),
            pushSyncCoordinator = null,
        )
        theSectionsStand()
    }

    @Test
    fun theSectionsStandForAPersonalMac() {
        val context = targetContext()
        val tmpDir = Files.createTempDirectory("lumenbox-me-mac").toFile()
        val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
        store.addConnection(
            InstallationConnection(
                id = "mac-me",
                connId = "c_mac-me",
                kind = InstallationConnection.Kind.PERSONAL_MAC,
                displayName = "Me Mac",
                serverOriginOrRelayUrl = "wss://relay.example/mac",
            ),
        )
        val revoked = mutableListOf<String>()
        val devices = listOf(
            PairedDeviceSummary(id = "dev-tablet", name = "Tablet", platform = "android"),
        )
        composeMePane(
            store = store,
            connectionId = "mac-me",
            installation = InstallationContext.PersonalMac(
                state = PersonalMacSessionState.Online(
                    installationId = "mac-me",
                    displayName = "Me Mac",
                    deviceId = "dev-phone",
                    mode = TransportPathMode.DIRECT,
                    selectedUrl = "https://mac.example",
                    scopes = emptyList(),
                    connectedAt = "2026-03-08T10:00:00+08:00",
                ),
                pendingOfflineActions = 0,
                pairedDevices = devices,
                onReconnect = {},
                onRefreshDevices = {},
                onRevokeDevice = { revoked += it },
            ),
            pushSyncCoordinator = null,
        )
        theSectionsStand()
        // The paired device of the Mac is listed, as it was before the tab was rebuilt.
        composeRule.onNodeWithTag("me-device-row-dev-tablet").performScrollTo().assertExists()
        composeRule.onNodeWithTag("me-device-remove-dev-tablet").assertDoesNotExist()
        composeRule.onNodeWithTag("me-manage-devices").performScrollTo().performClick()
        // Removing it is asked about first: one tap ends nothing.
        composeRule.onNodeWithTag("me-device-remove-dev-tablet").performScrollTo().performClick()
        composeRule.runOnIdle { assertEquals(emptyList<String>(), revoked) }
        composeRule.onNodeWithTag("me-device-remove-confirm").performClick()
        composeRule.runOnIdle { assertEquals(listOf("dev-tablet"), revoked) }
    }

    @Test
    fun thePushCardIsReachableAndItsChipsWriteThePreference() {
        val context = targetContext()
        val tmpDir = Files.createTempDirectory("lumenbox-me-push").toFile()
        val store = seedOrgStore(tmpDir, "org-push", "Push Corp", "push-host")
        // Offline: a chip's choice is kept on this phone, and the switch can tell nobody yet.
        store.updatePresence("org-push", InstallationPresence.Disconnected(lastSeenAt = null))
        val coordinator = DevicePushSyncCoordinator(
            store = store,
            gatewayClient = PushGatewayClient(store = store),
            transportForConnection = { null },
        )
        composeMePane(
            store = store,
            connectionId = "org-push",
            installation = orgInstallation(store, orgCoordinator(context, store)),
            pushSyncCoordinator = coordinator,
        )
        val unavailable = composeRule.activity.getString(R.string.push_background_unavailable)
        val fallback = composeRule.activity.getString(R.string.push_background_check_app)
        composeRule.onNodeWithText(unavailable).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(fallback).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("me-push-card").assertDoesNotExist()
        composeRule.onNodeWithTag("me-push-all-switch").assertDoesNotExist()
        composeRule.onNodeWithTag("me-show-preferences").performScrollTo().performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.push_saved_only)).performScrollTo().assertIsDisplayed()
        assertEquals(PushNotificationLevel.NEEDS_YOU_AND_COMPLETIONS, coordinator.readPreferences("org-push").level)
        // One switch for every installation, both ways: turning it off is what remembers what each
        // installation had, and turning it on gives that back.
        composeRule.onNodeWithTag("me-push-all-switch").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 20_000) {
            composeRule.onAllNodesWithTag("me-push-all-outcome", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(PushNotificationLevel.OFF, coordinator.readPreferences("org-push").level)
        composeRule.onNodeWithTag("me-push-all-switch").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 20_000) {
            coordinator.readPreferences("org-push").level == PushNotificationLevel.NEEDS_YOU_AND_COMPLETIONS
        }
        composeRule.onNodeWithTag("me-push-all-outcome", useUnmergedTree = true).assertExists()
        // And the chips of this installation's own card still write the preference.
        composeRule.onNodeWithTag("me-push-level-off").performScrollTo().performClick()
        assertEquals(PushNotificationLevel.OFF, coordinator.readPreferences("org-push").level)
    }

    @Test
    fun aBuildWithANativePushChannelDoesNotShowTheStandardBuildWarning() {
        val tmpDir = Files.createTempDirectory("lumenbox-me-push-provider").toFile()
        val store = seedOrgStore(tmpDir, "org-push-provider", "Push Corp", "push-host")
        val coordinator = DevicePushSyncCoordinator(
            store = store,
            gatewayClient = PushGatewayClient(store = store),
            transportForConnection = { null },
        )
        composeRule.runOnUiThread {
            composeRule.activity.setContent {
                MaterialTheme {
                    PushPreferencesSectionCard(
                        connectionId = "org-push-provider",
                        isOnline = false,
                        store = store,
                        pushSyncCoordinator = coordinator,
                        includesNativeChannel = true,
                    )
                }
            }
        }
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.push_wake_only_title)).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.push_background_unavailable)).assertDoesNotExist()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.push_background_check_app)).assertDoesNotExist()
    }

    @Test
    fun theConnectionSentenceTellsTheStatusesApart() {
        val context = targetContext()
        val tmpDir = Files.createTempDirectory("lumenbox-me-status").toFile()
        val store = seedOrgStore(tmpDir, "org-status", "Status Corp", "status-host")
        val coordinator = orgCoordinator(context, store)
        fun statusText(): String {
            val node = composeRule.onNodeWithTag("me-installation-status-org-status", useUnmergedTree = true)
            return node.fetchSemanticsNode().config[SemanticsProperties.Text].first().text
        }
        store.updatePresence("org-status", InstallationPresence.Disconnected(lastSeenAt = "2026-03-08T10:00:00+08:00"))
        composeMePane(
            store = store,
            connectionId = "org-status",
            installation = orgInstallation(store, coordinator),
            pushSyncCoordinator = null,
        )
        composeRule.onNodeWithTag("me-section-installations").performScrollTo()
        val away = statusText()
        assertTrue(away.isNotBlank())

        store.updatePresence("org-status", InstallationPresence.OnlineDirect)
        composeMePane(
            store = store,
            connectionId = "org-status",
            installation = orgInstallation(store, coordinator),
            pushSyncCoordinator = null,
        )
        composeRule.onNodeWithTag("me-section-installations").performScrollTo()
        val connected = statusText()
        assertTrue(connected.isNotBlank())
        assertNotEquals(away, connected)

        store.updatePresence(
            "org-status",
            InstallationPresence.HostSleeping(lastSeenAt = "2026-03-08T10:00:00+08:00"),
        )
        composeMePane(
            store = store,
            connectionId = "org-status",
            installation = orgInstallation(store, coordinator),
            pushSyncCoordinator = null,
        )
        composeRule.onNodeWithTag("me-section-installations").performScrollTo()
        val asleep = statusText()
        assertTrue(asleep.isNotBlank())
        assertNotEquals(connected, asleep)
    }

    @Test
    fun whyNoNotificationShowsWhereItStopsAndWhatCannotBeSeen() {
        // The first link reads the system's permission; granted here, so the first block on this
        // phone is the push token this build honestly has none of.
        runCatching {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                targetContext().packageName,
                Manifest.permission.POST_NOTIFICATIONS,
            )
        }
        val context = targetContext()
        val tmpDir = Files.createTempDirectory("lumenbox-me-why").toFile()
        val store = seedOrgStore(tmpDir, "org-why", "Why Corp", "why-host")
        val coordinator = DevicePushSyncCoordinator(
            store = store,
            gatewayClient = PushGatewayClient(store = store),
            transportForConnection = { null },
        )
        composeMePane(
            store = store,
            connectionId = "org-why",
            installation = orgInstallation(store, orgCoordinator(context, store)),
            pushSyncCoordinator = coordinator,
        )
        composeRule.onNodeWithTag("me-diagnosis-entry").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 20_000) {
            composeRule.onAllNodesWithTag("me-diagnosis-row-push_token", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        for (stage in listOf(
            "system_permission",
            "push_token",
            "told_installation",
            "level",
            "quiet_hours",
            "focus_mode",
            "installation_reachable",
        )) {
            composeRule.onNodeWithTag("me-diagnosis-row-$stage", useUnmergedTree = true)
                .performScrollTo().assertExists()
        }
        // The token is the one link blocked here, and it says so; the focus mode is the one this
        // app cannot see, and it says that instead.
        composeRule.onNode(
            hasTestTag("me-diagnosis-row-push_token")
                .and(hasAnyDescendant(hasTestTag("me-diagnosis-stopped-here"))),
            useUnmergedTree = true,
        ).assertExists()
        composeRule.onNode(
            hasTestTag("me-diagnosis-row-focus_mode")
                .and(hasAnyDescendant(hasTestTag("me-diagnosis-cannot-see"))),
            useUnmergedTree = true,
        ).assertExists()
        assertEquals(
            1,
            composeRule.onAllNodesWithTag("me-diagnosis-stopped-here", useUnmergedTree = true)
                .fetchSemanticsNodes().size,
        )
    }

    @Test
    fun theAppLockCoverComesAndGoesWithTheController() {
        val controller = composeRule.activity.appLock
        controller.disable()
        try {
            controller.enable()
            controller.onEvent(AppLockEvent.OPENED)
            composeRule.onNodeWithTag("me-app-lock-cover").assertExists()
            // Going to the background and coming back keeps it covered; the asking is the
            // activity's business, not this test's.
            controller.onEvent(AppLockEvent.WENT_TO_BACKGROUND)
            composeRule.onNodeWithTag("me-app-lock-cover").assertExists()
            controller.onEvent(AppLockEvent.CAME_BACK)
            composeRule.onNodeWithTag("me-app-lock-cover").assertExists()
            // Only a success uncovers it.
            controller.onEvent(AppLockEvent.UNLOCKED)
            composeRule.onNodeWithTag("me-app-lock-cover").assertDoesNotExist()
        } finally {
            controller.disable()
        }
    }

    @Test
    fun exportingTheBundleCarriesNoCanary() {
        val tmpDir = Files.createTempDirectory("lumenbox-me-export").toFile()
        val store = seedOrgStore(tmpDir, "id-canary-7", "name-canary-7", "host-canary-7")
        store.updatePresence("id-canary-7", InstallationPresence.Disconnected(lastSeenAt = null))
        val coordinator = DevicePushSyncCoordinator(
            store = store,
            gatewayClient = PushGatewayClient(store = store),
            transportForConnection = { null },
        )
        val file = MeDiagnostics.export(
            context = targetContext(),
            store = store,
            statusOf = { connection ->
                MeDiagnostics.statusOf(
                    connection,
                    personalState = null,
                    paneConnectionId = null,
                    lastFailures = emptyMap(),
                )
            },
            pushLevelOf = MeDiagnostics.pushLevelOf(coordinator),
        )
        assertNotNull("the bundle was written", file)
        val text = file!!.readText()
        for (canary in listOf("id-canary-7", "name-canary-7", "host-canary-7")) {
            assertTrue("the bundle does not name $canary", !text.contains(canary))
        }
        assertTrue(text.contains("lumenbox-diagnostics"))
        file.delete()
    }
}
