package com.lumenopen.lumenbox.app

import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lumenopen.lumenbox.app.ui.CameraQrPairingScreen
import com.lumenopen.lumenbox.app.ui.OrganisationDiscoveryQrScannerDialog
import com.lumenopen.lumenbox.pairing.PairingQrDecoder
import com.lumenopen.lumenbox.pairing.QrScanOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CameraOrganisationConfirmationOnDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val local = "lumenbox://pair#server=http%3A%2F%2F127.0.0.1%3A8080&code=fixture-code"
    private val serverUrl = "https://org.example.test"
    private val phone = "lumenbox://pair#server=https%3A%2F%2Forg.example.test&code=fixture-code"
    private var enteringAddress = false
    private val confirmed = mutableListOf<QrScanOutcome.Organisation>()

    private fun showPersonal(uri: String? = null) {
        composeRule.runOnUiThread {
            composeRule.activity.setContent {
                CameraQrPairingScreen(
                    initialPairingUri = uri,
                    isBusy = false,
                    externalError = null,
                    onPairRequested = { _, _, _ -> error("Unexpected personal pairing") },
                    onEnterOrganisationAddress = { enteringAddress = true },
                    onOrganisationConfirmed = { confirmed.add(it) },
                    onCancel = {},
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun confirm(title: Int, message: Int, action: Int, expected: QrScanOutcome.Organisation) {
        for (id in listOf(title, message, action)) {
            composeRule.onNodeWithText(composeRule.activity.getString(id)).assertIsDisplayed()
        }
        composeRule.onNodeWithText(serverUrl).assertIsDisplayed()
        composeRule.onNodeWithText("fixture-code", substring = true).assertDoesNotExist()
        assertTrue(confirmed.isEmpty())
        composeRule.onNodeWithTag("organisation-discovery-continue").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(expected), confirmed)
    }

    private fun confirmCode() = confirm(
        R.string.organisation_code_confirm_title,
        R.string.organisation_code_confirm_message,
        R.string.organisation_code_sign_in,
        QrScanOutcome.OrganisationOffer(serverUrl, "fixture-code"),
    )

    @Test
    fun noNamesBeforeScanning() {
        showPersonal()
        for (id in listOf(R.string.pairing_mac_name, R.string.pairing_mac_default, R.string.pairing_phone_name)) {
            composeRule.onNodeWithText(composeRule.activity.getString(id)).assertDoesNotExist()
        }
    }

    @Test
    fun discoveryConfirmationContinuesDirectlyAfterItsSingleConfirmation() {
        showPersonal("lumenbox://org#server=https%3A%2F%2Forg.example.test")
        confirm(
            R.string.organisation_discovery_confirm_title,
            R.string.organisation_discovery_confirm_message,
            R.string.organisation_discovery_continue,
            QrScanOutcome.OrganisationDiscoveryOffer(serverUrl),
        )
    }

    @Test
    fun personalScannerConfirmsAnOrganisationSignInCodeOnce() {
        showPersonal(phone)
        confirmCode()
    }

    @Test
    fun personalScannerExplainsLocalOrganisationAddress() {
        showPersonal(local)
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.organisation_scan_loopback)).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.organisation_enter_address)).performClick()
        assertTrue(enteringAddress)
        assertTrue(confirmed.isEmpty())
    }

    @Test
    fun organisationScannerExplainsLocalAddressThenAcceptsReachableServer() {
        lateinit var scan: (QrScanOutcome) -> Unit
        composeRule.runOnUiThread {
            composeRule.activity.setContent {
                OrganisationDiscoveryQrScannerDialog(
                    onCancel = {},
                    onContinue = { confirmed.add(it) },
                    camera = { scan = it },
                )
            }
        }
        composeRule.runOnIdle { scan(PairingQrDecoder.evaluateDecodedText(local)) }
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.organisation_scan_loopback)).assertIsDisplayed()
        composeRule.runOnIdle { scan(PairingQrDecoder.evaluateDecodedText(phone)) }
        confirmCode()
    }
}
