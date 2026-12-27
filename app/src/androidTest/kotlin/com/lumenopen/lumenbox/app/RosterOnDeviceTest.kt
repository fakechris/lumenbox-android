package com.lumenopen.lumenbox.app

import android.content.res.Configuration
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.ui.InstallationContext
import com.lumenopen.lumenbox.app.ui.InstallationPane
import com.lumenopen.lumenbox.app.ui.LocalFormats
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.conversation.LightManagementCoordinator
import com.lumenopen.lumenbox.desktop.ReadOnlyDesktopSessionCoordinator
import com.lumenopen.lumenbox.generated.models.Agent
import com.lumenopen.lumenbox.generated.models.AgentPage
import com.lumenopen.lumenbox.generated.models.Conversation
import com.lumenopen.lumenbox.generated.models.ConversationPage
import com.lumenopen.lumenbox.generated.models.InboxItem
import com.lumenopen.lumenbox.generated.models.InboxPage
import com.lumenopen.lumenbox.generated.models.Work
import com.lumenopen.lumenbox.generated.models.WorkPage
import com.lumenopen.lumenbox.inbox.InboxCache
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.relay.TransportPathMode
import com.lumenopen.lumenbox.session.PersonalMacSessionState
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationPresence
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.OffsetDateTime
import java.util.Locale

/**
 * The roster, the first screen (INV-2760), on a device: the three tabs of the shell, one row per
 * agent of the installation with its status sentence as the row's second line, and the needs-you
 * box that adds every installation's share up — three rows, then the overflow line, the rest of
 * what waits kept out of sight. The store is seeded and a transport answers as the contract says,
 * exactly as `NeedDockOnDeviceTest` does; nothing here reads a word of the interface in any one
 * language — the items' own words and the test tags only.
 */
@RunWith(AndroidJUnit4::class)
class RosterOnDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun theRosterShowsTheTabsOneRowPerAgentTheBoxAndARowOfItOpensItsConversation() {
        val tmpDir = Files.createTempDirectory("lumenbox-roster").toFile()
        val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
        store.addConnection(
            InstallationConnection(
                id = "org-a",
                connId = "c_a",
                kind = InstallationConnection.Kind.ORGANISATION,
                displayName = "Roster Corp",
                serverOriginOrRelayUrl = "https://a.lumenbox.example",
            ),
        )
        store.addConnection(
            InstallationConnection(
                id = "org-b",
                connId = "c_b",
                kind = InstallationConnection.Kind.ORGANISATION,
                displayName = "Other Corp",
                serverOriginOrRelayUrl = "https://b.lumenbox.example",
            ),
        )
        // The sessions would have: both hosts reachable, so both shares count in the box.
        store.updatePresence("org-a", InstallationPresence.OnlineDirect)
        store.updatePresence("org-b", InstallationPresence.OnlineRelay)

        // Five things wait: the box's three, then two beyond it — one of them on another
        // installation, read from that installation's own cache.
        val waitingHere = listOf(
            InboxItem(
                id = "outbox:o_1",
                kind = "outbox",
                title = "Send weekly report",
                detail = "A draft waits to be sent.",
                decision = true,
                actions = listOf("approve", "reject"),
                stepUpRequired = false,
                agentId = "agent-1",
                agentName = "Nova",
                conversationId = "conv-a",
            ),
            InboxItem(
                id = "approval:ap_1",
                kind = "approval",
                title = "Run shell command",
                detail = "A tool call waits for consent.",
                decision = true,
                actions = listOf("allow", "deny"),
                stepUpRequired = false,
                agentId = "agent-2",
                agentName = "Ora",
                conversationId = "conv-b",
            ),
            InboxItem(
                id = "question:q_1",
                kind = "question",
                title = "Which region?",
                detail = "One word is enough.",
                decision = true,
                actions = listOf("answer"),
                stepUpRequired = false,
                agentId = "agent-1",
                agentName = "Nova",
                conversationId = "conv-a",
            ),
            InboxItem(
                id = "question:q_2",
                kind = "question",
                title = "Deploy on Friday?",
                detail = "A yes or a no.",
                decision = true,
                actions = listOf("answer"),
                stepUpRequired = false,
                agentId = "agent-2",
                agentName = "Ora",
                conversationId = "conv-b",
            ),
        )
        val waitingElsewhere = InboxItem(
            id = "question:q_9",
            kind = "question",
            title = "Other server question",
            detail = "It waits on the other installation.",
            decision = true,
            actions = listOf("answer"),
            stepUpRequired = false,
            agentId = "agent-9",
            agentName = "Elsewhere",
        )

        val now = OffsetDateTime.now()
        val agents = listOf(
            Agent(
                id = "agent-1",
                name = "Nova",
                boxId = "box-1",
                boxName = "Box 1",
                teams = listOf("release"),
                status = "idle",
                isHome = false,
                title = "release manager",
                hasDesktop = true,
            ),
            Agent(
                id = "agent-2",
                name = "Ora",
                boxId = "box-1",
                boxName = "Box 1",
                teams = listOf("release"),
                status = "idle",
                isHome = false,
                title = "bookkeeper",
                hasDesktop = false,
            ),
            Agent(
                id = "agent-3",
                name = "Rex",
                boxId = "box-2",
                boxName = "Box 2",
                teams = listOf("support", "release"),
                status = "working",
                isHome = false,
                title = null,
                hasDesktop = true,
            ),
        )
        val conversations = listOf(
            Conversation(
                id = "conv-a",
                agentId = "agent-1",
                agentName = "Nova",
                kind = "main",
                title = "Nova's chat",
                running = false,
                canWrite = true,
                updatedAt = now.minusMinutes(5),
            ),
            Conversation(
                id = "conv-b",
                agentId = "agent-2",
                agentName = "Ora",
                kind = "main",
                title = "Ora's chat",
                running = false,
                canWrite = true,
                updatedAt = now.minusMinutes(30),
            ),
            Conversation(
                id = "conv-c",
                agentId = "agent-3",
                agentName = "Rex",
                kind = "main",
                title = "Rex's chat",
                running = false,
                canWrite = true,
                updatedAt = now.minusMinutes(60),
            ),
        )
        val doingWork = listOf(
            Work(
                id = "w_1",
                title = "Doing one",
                state = "doing",
                topLevelId = "t_1",
                waitsOnMe = false,
                deliverableIds = emptyList(),
                createdAt = now,
                updatedAt = now,
                agentId = "agent-3",
            ),
            Work(
                id = "w_2",
                title = "Doing two",
                state = "doing",
                topLevelId = "t_2",
                waitsOnMe = false,
                deliverableIds = emptyList(),
                createdAt = now,
                updatedAt = now,
                agentId = "agent-3",
            ),
        )
        val transport = ApiTransport { request ->
            val body = when {
                request.path.startsWith("/api/v1/inbox") ->
                    LumenBoxJson.default.encodeToString(
                        InboxPage.serializer(),
                        InboxPage(items = waitingHere),
                    )
                request.path.startsWith("/api/v1/agents") ->
                    LumenBoxJson.default.encodeToString(AgentPage.serializer(), AgentPage(items = agents))
                request.path.startsWith("/api/v1/conversations") ->
                    LumenBoxJson.default.encodeToString(
                        ConversationPage.serializer(),
                        ConversationPage(items = conversations),
                    )
                request.path.startsWith("/api/v1/work") ->
                    LumenBoxJson.default.encodeToString(WorkPage.serializer(), WorkPage(items = doingWork))
                else -> "{}"
            }
            TransportResponse(200, mapOf("etag" to "\"etag-roster\""), body.toByteArray(StandardCharsets.UTF_8))
        }

        // The other installation's share, as its own cache keeps it — nothing refreshes it here,
        // exactly as the box reads an installation this pane is not the pane of.
        InboxCache.write(
            store.openOfflineStore("org-b"),
            listOf(waitingElsewhere),
        )

        val inboxCoordinator = NeedsYouInboxCoordinator(
            connectionId = "org-a",
            store = store,
            transportProvider = { transport },
        )
        val conversationCoordinator = ConversationAndBoardCoordinator(
            connectionId = "org-a",
            store = store,
            transportProvider = { transport },
        )
        val lightManagementCoordinator = LightManagementCoordinator(
            connectionId = "org-a",
            store = store,
            transportProvider = { transport },
        )
        val desktopCoordinator = ReadOnlyDesktopSessionCoordinator(
            connectionId = "org-a",
            store = store,
            transportProvider = { transport },
            streamOpenerProvider = { null },
        )
        runBlocking { inboxCoordinator.refreshInbox() }

        composeRule.runOnUiThread {
            composeRule.activity.setContent {
                MaterialTheme {
                    val projections by store.projections.collectAsState()
                    InstallationPane(
                        installationId = "org-a",
                        installationName = "Roster Corp",
                        store = store,
                        projections = projections,
                        installation = InstallationContext.PersonalMac(
                            state = PersonalMacSessionState.Online(
                                installationId = "org-a",
                                displayName = "Roster Corp",
                                deviceId = "dev-test",
                                mode = TransportPathMode.DIRECT,
                                selectedUrl = "https://a.lumenbox.example",
                                scopes = emptyList(),
                                connectedAt = now.toString(),
                            ),
                            pendingOfflineActions = 0,
                            pairedDevices = emptyList(),
                            onReconnect = {},
                            onRefreshDevices = {},
                            onRevokeDevice = {},
                            onUnpairMac = {},
                        ),
                        inboxCoordinator = inboxCoordinator,
                        conversationCoordinator = conversationCoordinator,
                        lightManagementCoordinator = lightManagementCoordinator,
                        desktopCoordinator = desktopCoordinator,
                        pushSyncCoordinator = null,
                        routedOpenTarget = null,
                        onConsumeRoutedOpenTarget = {},
                        onImmersiveConversationChanged = {},
                        onOpenNeedsYouEntry = {},
                    )
                }
            }
        }

        // The three tabs of the shell stand.
        composeRule.onNodeWithTag("shell-tab-conversations").assertIsDisplayed()
        composeRule.onNodeWithTag("shell-tab-matters").assertIsDisplayed()
        composeRule.onNodeWithTag("shell-tab-me").assertIsDisplayed()

        // The box first — it is at the top on any screen: the three tightest, then the overflow
        // line; the rest stays out of sight. A box row says its words in one line — verb, title,
        // agent — so the titles are matched within the line rather than whole.
        composeRule.onNodeWithTag("roster-needs-you-box", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Send weekly report", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Run shell command", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Which region?", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("roster-box-row-0", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("roster-box-row-1", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("roster-box-row-2", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("roster-box-more", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Deploy on Friday?", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Other server question", substring = true).assertDoesNotExist()

        // One row per agent, each with its status sentence as the second line. The roster is a list
        // that scrolls: on a short screen (CI's is 731dp tall) the third row's second line is below
        // the fold, so the list is scrolled to it rather than the screen asked to be tall.
        composeRule.onNodeWithTag("roster-row-agent-3", useUnmergedTree = true).performScrollTo()
        composeRule.onNodeWithTag("roster-row-agent-1", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("roster-row-agent-2", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("roster-row-agent-3", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("roster-row-status-agent-1", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("roster-row-status-agent-2", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("roster-row-status-agent-3", useUnmergedTree = true).assertIsDisplayed()
        // The rows carry the agents' own words, and agent-1's desktop is offered.
        composeRule.onNodeWithText("Nova", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Ora", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Rex", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("roster-row-desktop-agent-1", useUnmergedTree = true).assertExists()

        // A row of the box opens the conversation its thing waits in, with the card up on the
        // dock (BoxRowOpen): the first row is the approval, which waits in Ora's chat.
        composeRule.onNodeWithTag("roster-box-row-0", useUnmergedTree = true).performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("need-dock-collapse", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        // The card is up: the dock stands, and its way out — the collapse button only an open card has — is on screen.
        composeRule.onNodeWithTag("need-dock").assertIsDisplayed()
        composeRule.onNodeWithTag("need-dock-collapse").assertIsDisplayed()
    }

    @Test
    fun anAgentWhoseConversationsCannotBeLookedUpIsSaidSoAndIsNotOfferedANewConversation() {
        val tmpDir = Files.createTempDirectory("lumenbox-roster-lookup").toFile()
        val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
        store.addConnection(
            InstallationConnection(
                id = "org-a",
                connId = "c_a",
                kind = InstallationConnection.Kind.ORGANISATION,
                displayName = "Roster Corp",
                serverOriginOrRelayUrl = "https://a.lumenbox.example",
            ),
        )
        store.updatePresence("org-a", InstallationPresence.OnlineDirect)
        val now = OffsetDateTime.now()
        val agents = listOf(
            Agent(id = "agent-1", name = "Nova", boxId = "box-1", boxName = "Box 1", teams = emptyList(), status = "idle", isHome = false, hasDesktop = true),
            Agent(id = "agent-2", name = "Ora", boxId = "box-1", boxName = "Box 1", teams = emptyList(), status = "idle", isHome = false, hasDesktop = true),
        )
        val notGiven = TransportResponse(
            statusCode = 500,
            headers = emptyMap(),
            body = """{"code":"internal","error":"later"}""".toByteArray(StandardCharsets.UTF_8),
        )
        // The list's newest page is not its whole — Ora's conversations are beyond it — and
        // asked for by name, Ora's are not given: whether Ora has one is not known either way.
        val transport = ApiTransport { request ->
            when {
                request.path.startsWith("/api/v1/conversations?agentId=") -> notGiven
                else -> {
                    val body = when {
                        request.path.startsWith("/api/v1/inbox") ->
                            LumenBoxJson.default.encodeToString(InboxPage.serializer(), InboxPage(items = emptyList()))
                        request.path.startsWith("/api/v1/agents") ->
                            LumenBoxJson.default.encodeToString(AgentPage.serializer(), AgentPage(items = agents))
                        request.path.startsWith("/api/v1/conversations") ->
                            LumenBoxJson.default.encodeToString(
                                ConversationPage.serializer(),
                                ConversationPage(
                                    items = listOf(
                                        Conversation(
                                            id = "conv-a",
                                            agentId = "agent-1",
                                            agentName = "Nova",
                                            kind = "main",
                                            title = "Nova's chat",
                                            running = false,
                                            canWrite = true,
                                            updatedAt = now.minusMinutes(5),
                                        ),
                                    ),
                                    nextCursor = "p2",
                                ),
                            )
                        request.path.startsWith("/api/v1/work") ->
                            LumenBoxJson.default.encodeToString(WorkPage.serializer(), WorkPage(items = emptyList()))
                        else -> "{}"
                    }
                    TransportResponse(200, mapOf("etag" to "\"etag-roster\""), body.toByteArray(StandardCharsets.UTF_8))
                }
            }
        }
        showRoster(store, transport)

        // One row per agent. A tap on Ora looks Ora's conversations up again…
        composeRule.waitUntil(timeoutMillis = 20_000) {
            composeRule.onAllNodesWithTag("roster-row-agent-2", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("roster-row-agent-2", useUnmergedTree = true).performScrollTo().performClick()

        // …and still they are not given: said on the roster, in the roster's words.
        composeRule.waitUntil(timeoutMillis = 20_000) {
            composeRule.onAllNodesWithTag("roster-notice", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.roster_lookup_failed), useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
        // The roster is still the screen: the new-conversation flow was not opened over it, as
        // it is for an agent known to have no conversation.
        composeRule.onNodeWithTag("roster-row-agent-1", useUnmergedTree = true).assertExists()
    }

    @Test
    fun needsYouCoverageEnglish() = checkCoverage(Locale.US)

    @Test
    fun needsYouCoverageChinese() = checkCoverage(Locale.SIMPLIFIED_CHINESE)

    private fun checkCoverage(locale: Locale) {
        val config = Configuration(composeRule.activity.resources.configuration).apply { setLocale(locale) }
        val context = composeRule.activity.createConfigurationContext(config)
        val store = InstallationStore(InMemoryKeyStoreVault(), Files.createTempDirectory("coverage").toFile())
        val lastSeen = "2026-12-25T17:42:30.123Z"
        store.addConnection(
            InstallationConnection(
                "org-a", "c_a", InstallationConnection.Kind.PERSONAL_MAC, "Studio Mac", "https://a.lumenbox.example",
                presence = InstallationPresence.Disconnected(lastSeen),
            ),
        )
        val failAgents = java.util.concurrent.atomic.AtomicBoolean(true)
        val transport = ApiTransport { request ->
            val status = if (request.path.startsWith("/api/v1/agents") && failAgents.get()) 503 else 200
            TransportResponse(status, emptyMap(), """{"items":[]}""".toByteArray())
        }
        showRoster(store, transport, config) { store.updatePresence("org-a", InstallationPresence.OnlineDirect) }

        fun text(id: Int, vararg args: Any) = composeRule.onNodeWithText(context.getString(id, *args))
        fun notEmptyClaim() {
            text(R.string.inbox_box_title, 0).assertDoesNotExist()
            text(R.string.inbox_box_none).assertDoesNotExist()
        }
        text(R.string.roster_offline_mac).assertExists()
        text(R.string.roster_empty_installation).assertDoesNotExist()
        text(R.string.inbox_box_unknown).assertIsDisplayed()
        notEmptyClaim()
        text(R.string.shell_last_online, requireNotNull(LocalFormats.conversationMoment(context, lastSeen))).assertIsDisplayed()
        composeRule.onNodeWithText(lastSeen, substring = true).assertDoesNotExist()
        store.updatePresence("org-a", InstallationPresence.Disconnected("invalid"))
        composeRule.onNodeWithText("invalid", substring = true).assertDoesNotExist()

        store.addConnection(
            InstallationConnection(
                "org-b", "c_b", InstallationConnection.Kind.ORGANISATION, "Work", "https://b.lumenbox.example",
                presence = InstallationPresence.OnlineDirect,
            ),
        )
        text(R.string.inbox_box_partial_none).assertIsDisplayed()
        notEmptyClaim()
        InboxCache.write(
            store.openOfflineStore("org-b"),
            listOf(
                InboxItem(
                    id = "question:q_9", kind = "question", title = "Which region?", detail = "Choose one",
                    decision = true, actions = listOf("answer"), stepUpRequired = false,
                ),
            ),
        )
        store.updatePresence("org-b", InstallationPresence.OnlineRelay)
        text(R.string.inbox_box_partial_title, 1).assertIsDisplayed()
        composeRule.onNodeWithTag("roster-box-row-0").assertIsDisplayed()
        composeRule.onNodeWithTag("roster-box-unreachable").assertIsDisplayed()

        InboxCache.write(store.openOfflineStore("org-b"), emptyList())
        text(R.string.shell_reconnect).performClick()
        text(R.string.inbox_box_title, 0).assertIsDisplayed()
        text(R.string.inbox_box_none).assertIsDisplayed()
        composeRule.onNodeWithTag("roster-box-unreachable").assertDoesNotExist()
        text(R.string.roster_load_failed).assertExists()
        text(R.string.roster_empty_installation).assertDoesNotExist()
        failAgents.set(false)
        text(R.string.organisation_discovery_retry).performScrollTo().performClick()
        text(R.string.roster_empty_installation).assertExists()

        val agent = Agent(
            id = "cached", name = "Nova", boxId = "box", boxName = "Studio", teams = emptyList(),
            status = "idle", isHome = false, hasDesktop = false,
        )
        val page = LumenBoxJson.default.encodeToString(AgentPage.serializer(), AgentPage(items = listOf(agent)))
        val seed = ApiTransport { TransportResponse(200, emptyMap(), page.toByteArray()) }
        runBlocking { LightManagementCoordinator("org-a", store, transportProvider = { seed }).readAllAgents() }
        store.updatePresence("org-a", InstallationPresence.Disconnected(lastSeen))
        composeRule.onNodeWithTag("roster-row-cached", useUnmergedTree = true).assertExists()
        text(R.string.roster_offline_mac).assertDoesNotExist()
        text(R.string.organisation_discovery_retry).assertDoesNotExist()
        text(R.string.inbox_box_partial_none).assertExists()

        failAgents.set(true)
        text(R.string.shell_reconnect).performClick()
        text(R.string.roster_refresh_failed).assertExists()
        composeRule.onNodeWithTag("roster-row-cached", useUnmergedTree = true).assertExists()
        failAgents.set(false)
        text(R.string.organisation_discovery_retry).performScrollTo().performClick()
        text(R.string.roster_empty_installation).assertExists()
        text(R.string.organisation_discovery_retry).assertDoesNotExist()
    }

    /** The roster of one installation, on screen, reading everything from [transport]. */
    private fun showRoster(
        store: InstallationStore,
        transport: ApiTransport,
        config: Configuration = composeRule.activity.resources.configuration,
        onReconnect: () -> Unit = {},
    ) {
        val localized = composeRule.activity.createConfigurationContext(config)
        val inboxCoordinator = NeedsYouInboxCoordinator(connectionId = "org-a", store = store, transportProvider = { transport })
        val conversationCoordinator = ConversationAndBoardCoordinator(connectionId = "org-a", store = store, transportProvider = { transport })
        val lightManagementCoordinator = LightManagementCoordinator(connectionId = "org-a", store = store, transportProvider = { transport })
        val desktopCoordinator = ReadOnlyDesktopSessionCoordinator(
            connectionId = "org-a",
            store = store,
            transportProvider = { transport },
            streamOpenerProvider = { null },
        )
        runBlocking { inboxCoordinator.refreshInbox() }

        composeRule.runOnUiThread {
            composeRule.activity.setContent {
                CompositionLocalProvider(LocalContext provides localized, LocalConfiguration provides config) {
                    val projections by store.projections.collectAsState()
                    val offline = projections.first { it.installationId == "org-a" }.presence as? InstallationPresence.Disconnected
                    InstallationPane(
                        installationId = "org-a",
                        installationName = "Roster Corp",
                        store = store,
                        projections = projections,
                        installation = InstallationContext.PersonalMac(
                            state = if (offline != null) {
                                PersonalMacSessionState.Disconnected("org-a", "Studio Mac", null, lastSeenAt = offline.lastSeenAt)
                            } else PersonalMacSessionState.Online(
                                installationId = "org-a",
                                displayName = "Roster Corp",
                                deviceId = "dev-test",
                                mode = TransportPathMode.DIRECT,
                                selectedUrl = "https://a.lumenbox.example",
                                scopes = emptyList(),
                                connectedAt = OffsetDateTime.now().toString(),
                            ),
                            pendingOfflineActions = 0,
                            pairedDevices = emptyList(),
                            onReconnect = onReconnect,
                            onRefreshDevices = {},
                            onRevokeDevice = {},
                            onUnpairMac = {},
                        ),
                        inboxCoordinator = inboxCoordinator,
                        conversationCoordinator = conversationCoordinator,
                        lightManagementCoordinator = lightManagementCoordinator,
                        desktopCoordinator = desktopCoordinator,
                        pushSyncCoordinator = null,
                        routedOpenTarget = null,
                        onConsumeRoutedOpenTarget = {},
                        onImmersiveConversationChanged = {},
                        onOpenNeedsYouEntry = {},
                    )
                }
            }
        }
    }
}
