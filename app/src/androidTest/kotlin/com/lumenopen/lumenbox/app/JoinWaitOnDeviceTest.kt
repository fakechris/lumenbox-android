package com.lumenopen.lumenbox.app

import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.app.ui.MultiInstallationShell
import com.lumenopen.lumenbox.auth.OrganisationTokenManager
import com.lumenopen.lumenbox.auth.PkceOAuthClient
import com.lumenopen.lumenbox.pairing.QrScanOutcome
import com.lumenopen.lumenbox.session.OrganisationSessionCoordinator
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.TransportResponse
import java.io.File
import java.net.UnknownHostException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** A phone whose person asked to join an organisation: it waits, and goes in by itself once an Admin approves. */
@RunWith(AndroidJUnit4::class)
class JoinWaitOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule val files = TemporaryFolder()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val vault = InMemoryKeyStoreVault()
    private lateinit var lease: SessionRuntime.Lease
    private lateinit var store: InstallationStore
    private lateinit var coordinator: OrganisationSessionCoordinator

    /** What the server says of the request; null is no answer at all. */
    @Volatile private var says: TransportResponse? = ASKED

    @Before
    fun askToJoin() {
        lease = SessionRuntime.acquire(instrumentation.targetContext)
        store = InstallationStore(vault, files.newFolder())
        coordinator = OrganisationSessionCoordinator(
            store = store,
            vault = vault,
            oauthClient = PkceOAuthClient(unauthenticatedRoundTrip = { _, request ->
                when (request.path) {
                    "/api/v1/meta" -> answer(200, """{"api":"1.37","server":"1","installation":{"mode":"organisation"},"capabilities":[],"preview":[]}""")
                    "/api/v1/auth/providers" -> answer(200, """{"items":[{"id":"dt","type":"dingtalk","displayName":"DingTalk"}]}""")
                    "/api/v1/auth/pair" -> ASKED
                    "/api/v1/auth/join/check" -> says ?: throw UnknownHostException()
                    else -> error(request.path)
                }
            }),
            tokenManager = OrganisationTokenManager(store, vault, files.newFolder(), refreshRoundTrip = { _, _ -> throw UnknownHostException() }),
            authenticatedRoundTrip = { _, _, _ -> throw UnknownHostException() },
        )
        runBlocking { coordinator.signInWithCode(QrScanOutcome.OrganisationOffer("https://studio.example.com", "code"), "Test phone") }
    }

    @After
    fun stop() = lease.close()

    private fun show() {
        compose.runOnUiThread {
            compose.activity.setContent {
                MaterialTheme {
                    MultiInstallationShell(
                        store = store,
                        runtime = lease.runtime,
                        organisationCoordinator = coordinator,
                        pendingScanLink = null,
                        onScanLinkTaken = {},
                        pendingOAuthCallbackUri = null,
                        onConsumeOAuthCallbackUri = {},
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun words(id: Int, vararg of: Any) = compose.activity.getString(id, *of)

    private fun await(tag: String) = compose.waitUntil(tag, 20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

    /** Android 13 only, as the scan's pictures are. */
    private fun picture(name: String) {
        if (Build.VERSION.SDK_INT < 33) return
        val folder = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        compose.waitForIdle()
        SystemClock.sleep(300) // the window's own fade
        val screen = instrumentation.uiAutomation.takeScreenshot() ?: return
        val language = compose.activity.resources.configuration.locales[0].language
        File(folder).mkdirs()
        File(folder, "android-join-$name-$language.png").outputStream().use { screen.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun theWaitingPageGoesInByItselfOnceApproved() {
        show()
        await("join-waiting")
        compose.onNodeWithText(words(R.string.join_waiting_message, "studio.example.com")).assertIsDisplayed()
        picture("waiting")

        // Off the network the wait goes on, and says so.
        says = null
        await("join-unreached")
        picture("unreached")

        says = LET_IN
        await("shell-tab-me")
        assertEquals("https://studio.example.com", store.listConnections().single().serverOriginOrRelayUrl)
        assertEquals("nothing waits any more", null, coordinator.joining.state.value)
        compose.onNodeWithTag("join-let-in").assertDoesNotExist()
    }

    @Test
    fun aWaitThatIsOverSaysSoAndSignsInAgain() {
        says = answer(400, """{"code":"join-wait-over","error":"-"}""")
        show()
        await("join-over")
        picture("over")
        compose.onNodeWithTag("join-sign-in-again").performClick()
        compose.waitUntil("the organisation looked up", 20_000) {
            compose.onAllNodesWithText(words(R.string.organisation_sign_in_provider_prompt)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun aDeclinedRequestSaysSoAndAsksAgain() {
        says = answer(400, """{"code":"join-declined","error":"-"}""")
        show()
        await("join-over")
        compose.onNodeWithText(words(R.string.join_declined_title)).assertIsDisplayed()
        compose.onNodeWithText(words(R.string.join_declined_message)).assertIsDisplayed()
        picture("declined")
        compose.onNodeWithTag("join-sign-in-again").assertTextEquals(words(R.string.join_ask_again)).performClick()
        compose.waitUntil("the organisation looked up", 20_000) {
            compose.onAllNodesWithText(words(R.string.organisation_sign_in_provider_prompt)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun besideAnotherAccountTheWaitIsARowAndNothingIsLeftUnasked() {
        store.addConnection(
            InstallationConnection("org-other", "conn-other", InstallationConnection.Kind.ORGANISATION, "River Lab", "https://river.example.com"),
        )
        show()
        await("shell-tab-me")
        compose.onNodeWithTag("shell-tab-me").performClick()
        await("me-joining")
        compose.onNodeWithTag("me-joining").performScrollTo()
        picture("row")
        compose.onNodeWithTag("me-joining").performClick()
        await("join-waiting")
        compose.onNodeWithText(words(R.string.pairing_back)).performClick()
        await("shell-tab-me")

        says = LET_IN
        runBlocking { coordinator.joining.check() }
        await("join-let-in")
        assertEquals("org-other", store.activeInstallationId.value)
        picture("let-in")
        compose.onNodeWithTag("join-switch").assertTextEquals(words(R.string.join_switch)).performClick()
        compose.waitUntil("switched", 20_000) { store.activeInstallationId.value != "org-other" }
        assertEquals(2, store.listConnections().size)
        assertNotEquals(null, store.findById(store.activeInstallationId.value!!))
    }

    @Test
    fun anAccountThatEndedIsNotOfferedAnyMore() {
        store.addConnection(
            InstallationConnection("org-other", "conn-other", InstallationConnection.Kind.ORGANISATION, "River Lab", "https://river.example.com"),
        )
        show()
        await("shell-tab-me")
        says = LET_IN
        runBlocking { coordinator.joining.check() }
        await("join-let-in")

        store.wipeConnection(store.listConnections().single { it.id != "org-other" }.id)
        compose.waitUntil("the question gone", 20_000) { compose.onAllNodesWithTag("join-let-in").fetchSemanticsNodes().isEmpty() }
        assertEquals(null, coordinator.joining.state.value)
        assertEquals("org-other", store.activeInstallationId.value)
    }

    @Test
    fun aWaitGivenUpLeavesTheFirstPage() {
        show()
        await("join-waiting")
        compose.onNodeWithTag("join-stop").performClick()
        compose.waitUntil("the first page", 20_000) {
            compose.onAllNodesWithText(words(R.string.scan_start_title)).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(null, coordinator.joining.state.value)
    }

    private companion object {
        fun answer(status: Int, body: String) = TransportResponse(status, body = body.encodeToByteArray())

        val ASKED = answer(200, """{"status":"asked_to_join","message":"Asked.","wait":{"token":"lbxw_1","checkAgainInSeconds":1}}""")
        val LET_IN = answer(
            200,
            """
            {"status":"authenticated",
             "tokens":{"deviceId":"dev_7","tokenType":"Bearer","accessToken":"access-1","expiresInSeconds":900,
              "accessTokenExpiresAt":"2026-12-31T10:15:00Z","refreshToken":"refresh-1","refreshTokenExpiresAt":"2027-01-31T10:00:00Z","scopes":["work:read"]},
             "me":{"id":"p_dee","name":"Dee","role":"driver","credential":{"id":"dev_7","kind":"device","label":"Test phone","scopes":["work:read"],
              "createdAt":"2026-12-31T10:00:00Z","expiresAt":"2027-12-31T10:00:00Z"}}}
            """.trimIndent(),
        )
    }
}
