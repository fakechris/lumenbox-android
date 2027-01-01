package com.lumenopen.lumenbox.app

import android.Manifest
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.lumenopen.lumenbox.app.ui.MacNames
import com.lumenopen.lumenbox.app.ui.MeAppearanceState
import com.lumenopen.lumenbox.app.ui.MeTheme
import com.lumenopen.lumenbox.app.ui.ScanScreen
import com.lumenopen.lumenbox.app.ui.ScanSteps
import com.lumenopen.lumenbox.app.ui.ShellSignInActions
import com.lumenopen.lumenbox.app.ui.codeIn
import com.lumenopen.lumenbox.auth.OAuthExchangeOutcome
import com.lumenopen.lumenbox.pairing.PairingCodeAnswer
import com.lumenopen.lumenbox.pairing.PairingQrDecoder
import com.lumenopen.lumenbox.pairing.QrScanOutcome
import com.lumenopen.lumenbox.pairing.ScanDoors
import com.lumenopen.lumenbox.pairing.ScanFlow
import com.lumenopen.lumenbox.relay.X25519Keypair
import java.io.File
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The scanner, and the page each code leads to, as the phone shows them. */
@RunWith(AndroidJUnit4::class)
class ScanOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val scope = CoroutineScope(Dispatchers.Main.immediate + Job())
    private val signInCode = read("lumenbox://pair#server=https%3A%2F%2Fbox.example.com&code=fixture-code")
    private val address = read("lumenbox://org#server=https%3A%2F%2Fbox.example.com")
    private val works = PairingCodeAnswer.Works("Acme Studio", "Lin Xia", 97)

    @Volatile private var answer: PairingCodeAnswer = works
    private val outcome = CompletableDeferred<OAuthExchangeOutcome>()
    private val spent = CopyOnWriteArrayList<Any>()

    /** Added to the phone's clock, as though the phone had slept. */
    @Volatile private var slept = 0L
    private val flow = ScanFlow(
        object : ScanDoors {
            override suspend fun describe(offer: QrScanOutcome.OrganisationOffer) = answer
            override suspend fun describe(offer: QrScanOutcome.ValidOffer) = answer
            override suspend fun signIn(offer: QrScanOutcome.OrganisationOffer): OAuthExchangeOutcome {
                spent += offer
                return outcome.await()
            }
            override suspend fun pair(offer: QrScanOutcome.ValidOffer, macName: String): Boolean {
                spent += macName
                outcome.await()
                return true
            }
        },
        scope,
        { SystemClock.elapsedRealtime() + slept },
    )

    private fun read(text: String) = PairingQrDecoder.evaluateDecodedText(text)

    private fun macCode(): QrScanOutcome {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val host = X25519Keypair.fromPrivateSeed(ByteArray(32) { (it + 1).toByte() }).publicKey
        return read(
            "lumenbox://pair#hostPub=${encoder.encodeToString(host)}&relay=wss%3A%2F%2Frelay.example.net%2Fv1" +
                "&route=rt_1&pairSecret=${encoder.encodeToString(ByteArray(32) { 7 })}",
        )
    }

    @Before
    fun allowTheCamera() = instrumentation.uiAutomation.grantRuntimePermission(
        instrumentation.targetContext.packageName, Manifest.permission.CAMERA,
    )

    @After
    fun stop() = scope.cancel()

    /** What the camera does when it reads a code. */
    private lateinit var camera: (QrScanOutcome) -> Unit
    private var link by mutableStateOf<String?>(null)
    private var covered by mutableStateOf(false)
    private val after = CopyOnWriteArrayList<String>()

    private fun show(names: MacNames = MacNames()) {
        compose.runOnUiThread {
            compose.activity.setContent {
                MeTheme(MeAppearanceState(compose.activity)) {
                    ScanScreen(flow, names, covered, camera = { onRead, _ -> camera = onRead })
                }
            }
        }
        compose.waitForIdle()
    }

    private fun words(id: Int, vararg of: Any) = compose.activity.getString(id, *of)

    private fun open(code: QrScanOutcome) {
        compose.runOnUiThread { flow.open(code) }
        compose.waitForIdle()
    }

    private fun assertTitle(id: Int, vararg of: Any) =
        compose.onNodeWithTag("scan-title").assertIsDisplayed().assertTextEquals(words(id, *of))

    private fun assertNowhere(text: String) =
        assertEquals(0, compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size)

    /**
     * A picture of the screen, kept with the run's other output. Android 13 only: before it, a page with a
     * code's names on it is in a secure window, which no picture shows.
     */
    private fun picture(name: String) {
        if (Build.VERSION.SDK_INT < 33) return
        val folder = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        compose.waitForIdle()
        instrumentation.waitForIdleSync()
        SystemClock.sleep(300) // the window's own fade
        val screen = instrumentation.uiAutomation.takeScreenshot() ?: return
        val language = compose.activity.resources.configuration.locales[0].language
        File(folder).mkdirs()
        File(folder, "android-scan-$name-$language.png").outputStream().use { screen.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun theHomeScreenOpensTheScannerAndTurningThePhoneKeepsIt() {
        picture("start")
        compose.onNodeWithText(words(R.string.scan_title)).performScrollTo().performClick()
        compose.onNodeWithTag("scan-photo").assertIsDisplayed()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("scan-enter").assertIsDisplayed()
        compose.onNodeWithTag("scan-close").performClick()
        compose.onNodeWithTag("scan").assertDoesNotExist()
        compose.onNodeWithText(words(R.string.scan_title)).assertIsDisplayed()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun theAppsBarHasOneScanButton() {
        var scans = 0
        var addresses = 0
        compose.runOnUiThread {
            compose.activity.setContent {
                MeTheme(MeAppearanceState(compose.activity)) {
                    Scaffold(topBar = {
                        TopAppBar(
                            title = { Text(words(R.string.app_name)) },
                            actions = { ShellSignInActions({ scans += 1 }, { addresses += 1 }) },
                        )
                    }) { padding -> Box(Modifier.fillMaxSize().padding(padding)) }
                }
            }
        }
        picture("bar")
        compose.onNodeWithTag("shell-scan").assertIsDisplayed().performClick()
        compose.onNodeWithText(words(R.string.pairing_add_installation)).performClick()
        compose.onNodeWithText(words(R.string.scan_use_address)).performClick()
        compose.onNodeWithText(words(R.string.pairing_add_installation)).performClick()
        compose.onNodeWithText(words(R.string.scan_title)).performClick()
        compose.runOnIdle {
            assertEquals(2, scans)
            assertEquals(1, addresses)
        }
    }

    @Test
    fun anOrganisationIsConfirmedOnceAndByItsName() {
        compose.runOnUiThread { flow.start() }
        show()
        compose.onNodeWithText(words(R.string.scan_hint)).assertIsDisplayed()
        picture("scanner")
        compose.runOnUiThread { flow.seen(signInCode) }
        assertTitle(R.string.scan_sign_in_to, "Acme Studio")
        compose.onNodeWithTag("scan-server").assertTextEquals("box.example.com")
        compose.onNodeWithTag("scan-account").assertTextEquals("Lin Xia")
        compose.onNodeWithText(words(R.string.scan_own_code)).performScrollTo().assertIsDisplayed()
        assertNowhere("fixture-code")
        picture("organisation")
        assertTrue(spent.isEmpty())

        compose.onNodeWithText(words(R.string.scan_sign_in_as, "Lin Xia")).performClick()
        compose.onNodeWithText(words(R.string.scan_connecting)).assertIsDisplayed()
        // Confirmed: there is nothing left to cancel.
        assertEquals(0, compose.onAllNodesWithTag("scan-cancel").fetchSemanticsNodes().size)
        assertEquals(listOf<Any>(signInCode), spent.toList())
    }

    @Test
    fun theNamesGoWhenTheCodesTimeIsOver() {
        show()
        for (code in listOf(signInCode, macCode())) {
            open(code)
            compose.onNodeWithText("Acme Studio", substring = true).assertIsDisplayed()
            slept += 97_000
            compose.runOnUiThread { flow.checkTime() }
            assertTitle(R.string.scan_expired)
            assertNowhere("Acme Studio")
            assertNowhere("Lin Xia")
            assertNowhere("box.example.com")
        }
        picture("expired")
        compose.onNodeWithTag("scan-again").performClick()
        compose.onNodeWithTag("scan-photo").assertIsDisplayed()
        assertTrue(spent.isEmpty())
    }

    @Test
    fun aMacIsConfirmedByItsNameAndOneOfThatNameGetsItsOwn() {
        answer = PairingCodeAnswer.Works("Studio Mac", "Ana", 97)
        show(MacNames(taken = setOf("Studio Mac")))
        open(macCode())
        assertTitle(R.string.scan_connect_title)
        compose.onNodeWithTag("scan-mac").assertTextEquals("Studio Mac")
        compose.onNodeWithText(words(R.string.pairing_mac_saved_as, "Studio Mac (2)")).assertExists()
        picture("mac")
        assertNowhere("relay.example.net")
        compose.onNodeWithTag("scan-details").performScrollTo().performClick()
        compose.onNodeWithText(words(R.string.scan_through, "wss://relay.example.net/v1")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("scan-confirm").performClick()
        compose.waitForIdle()
        assertEquals(listOf<Any>("Studio Mac (2)"), spent.toList())
    }

    @Test
    fun aMacThatCannotSayItsNameCanBeGivenOne() {
        answer = PairingCodeAnswer.NOT_SAID
        show()
        open(macCode())
        compose.onNodeWithText(words(R.string.pairing_mac_saved_as, words(R.string.pairing_mac_default))).assertExists()
        compose.onNodeWithTag("scan-mac-name").performScrollTo().performTextInput("Travel")
        compose.onNodeWithTag("scan-confirm").performClick()
        compose.waitForIdle()
        assertEquals(listOf<Any>("Travel"), spent.toList())
    }

    @Test
    fun aServerThatOnlyNamesItselfIsConfirmedByItsAddress() {
        answer = PairingCodeAnswer.NOT_SAID
        show()
        open(signInCode)
        assertTitle(R.string.scan_sign_in_to, "box.example.com")
        compose.onNodeWithText(words(R.string.scan_sign_in)).assertIsDisplayed()
        compose.onNodeWithTag("scan-cancel").performClick()
        compose.onNodeWithTag("scan").assertDoesNotExist()
        assertTrue(spent.isEmpty())
    }

    @Test
    fun eachCodeThatLeadsNowhereSaysWhyAndWhatToDo() {
        show()
        for ((code, said, page) in listOf(
            Triple(signInCode, PairingCodeAnswer.Used, R.string.scan_used to R.string.scan_used_message),
            Triple(signInCode, PairingCodeAnswer.Expired, R.string.scan_expired to R.string.scan_expired_message),
            Triple(macCode(), PairingCodeAnswer.Unknown, R.string.scan_unknown to R.string.scan_unknown_message),
            Triple(read("https://example.com/menu"), works, R.string.scan_not_ours to R.string.scan_where),
            Triple(QrScanOutcome.NoQrFound, works, R.string.scan_photo_none to R.string.scan_where),
            Triple(
                read("lumenbox://org#server=http%3A%2F%2F127.0.0.1%3A8080"), works,
                R.string.scan_unknown to R.string.organisation_scan_loopback,
            ),
        )) {
            answer = said
            open(code)
            assertTitle(page.first)
            compose.onNodeWithTag("scan-message").assertIsDisplayed().assertTextEquals(words(page.second))
            compose.onNodeWithTag("scan-again").performClick()
            compose.onNodeWithTag("scan-photo").assertIsDisplayed()
        }
        answer = PairingCodeAnswer.Used
        open(signInCode)
        picture("used")
    }

    @Test
    fun anAddressTypedByHandGoesToItsSignIn() {
        compose.runOnUiThread { flow.start() }
        show()
        compose.onNodeWithTag("scan-enter").performClick()
        compose.onNodeWithTag("scan-go").assertIsNotEnabled()
        compose.onNodeWithTag("scan-text").performTextInput("box.example.com")
        picture("by-hand")
        compose.onNodeWithTag("scan-go").performClick()
        compose.runOnIdle { assertEquals(ScanFlow.Phase.AtAddress("box.example.com"), flow.phase.value) }
        open(address)
        compose.runOnIdle { assertEquals(ScanFlow.Phase.AtAddress("https://box.example.com"), flow.phase.value) }
    }

    @Test
    fun aCodeInTheCamerasSightDoesNotTakeThePageAwayWhileTyping() {
        compose.runOnUiThread { flow.start() }
        show()
        compose.onNodeWithTag("scan-enter").performClick()
        compose.onNodeWithTag("scan-text").performTextInput("box.exam")
        compose.runOnUiThread { camera(signInCode) }
        compose.onNodeWithTag("scan-text").assertIsDisplayed()
        compose.onNodeWithText(words(R.string.pairing_cancel)).performClick()
        compose.runOnUiThread { camera(signInCode) }
        assertTitle(R.string.scan_sign_in_to, "Acme Studio")
    }

    @Test
    fun nothingOfAScanIsShownWhileTheAppIsLocked() {
        covered = true
        show()
        open(signInCode)
        compose.onNodeWithTag("scan").assertDoesNotExist()
        assertNowhere("Acme Studio")
        compose.runOnUiThread { covered = false }
        assertTitle(R.string.scan_sign_in_to, "Acme Studio")
    }

    @Test
    fun aLinkThatComesDuringASignInIsReadOnceThatHasEnded() {
        compose.runOnUiThread {
            compose.activity.setContent {
                ScanSteps(flow, link, { link = null; after += "link" }, { after += "arrived" }, { after += it }, { after += "waiting" })
            }
        }
        open(signInCode)
        compose.runOnUiThread { flow.confirm() }
        compose.runOnUiThread { link = "lumenbox://pair#server=https%3A%2F%2Fother.example.com&code=two" }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), after.toList())
        outcome.complete(
            OAuthExchangeOutcome.Authenticated(
                connId = "conn_1", deviceId = "dev_1", accessToken = "a", expiresInSeconds = 900, refreshToken = "r",
                scopes = emptyList(), principalName = "Lin Xia",
            ),
        )
        compose.waitUntil(timeoutMillis = 5_000L) { after.size == 2 && flow.phase.value is ScanFlow.Phase.Confirming }
        assertEquals(listOf("arrived", "link"), after.toList())
        compose.runOnUiThread { link = "lumenbox://org#server=https%3A%2F%2Fbox.example.com" }
        compose.waitUntil(timeoutMillis = 5_000L) { flow.phase.value == ScanFlow.Phase.Closed }
        assertEquals(listOf("arrived", "link", "link", "https://box.example.com"), after.toList())
    }

    @Test
    fun aCodeInAPhotoIsRead() {
        val side = 2_400
        val text = "lumenbox://pair#server=https%3A%2F%2Fbox.example.com&code=fixture-code"
        val code = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 900, 900)
        val pixels = IntArray(side * side) { at ->
            val x = at % side - 700
            val y = at / side - 1_200
            if (x in 0 until 900 && y in 0 until 900 && code[x, y]) 0xFF202020.toInt() else 0xFFF0EEE8.toInt()
        }
        val photo = File(instrumentation.targetContext.cacheDir, "scan-photo.png")
        try {
            val picture = Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
            photo.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val resolver = instrumentation.targetContext.contentResolver
            assertEquals(signInCode, codeIn(resolver, Uri.fromFile(photo)))
            photo.writeText("not a picture")
            assertEquals(QrScanOutcome.NoQrFound, codeIn(resolver, Uri.fromFile(photo)))
        } finally {
            photo.delete()
        }
    }
}
